// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;

/** Frozen revision diff and conservative source classification, independent of coverage formats. */
final class FrozenRevisionChanges
{
	SourceChanges explicitChanges(File projectDir, SelectionRevisionInterval interval, List<String> triggers,
			Set<ExecutableTestIdentity> headTests)
	{
		try {
		List<PathChange> changes = new ArrayList<>();
		parseChanges(new GitRevisionAccess(projectDir).output("diff", "--name-status", "--find-renames",
				interval.effectiveBaseRevision() + ".." + interval.effectiveHeadRevision()), changes);
		return analyzePaths(changes, triggers == null ? List.of() : triggers, headTests);
		} catch (RuntimeException failure) {
			return new SourceChanges(Set.of(), Set.of(), Set.of(), "Unsafe selector analysis: " + safeMessage(failure));
		}
	}

	record SourceChanges(Set<String> changedClasses, Set<String> changedPaths,
			Set<String> changedTestContainers, String unsafeReason) {}

	private SourceChanges analyzePaths(List<PathChange> changes, List<String> fullSuiteTriggers,
			Set<ExecutableTestIdentity> headTests)
	{
		Set<String> changedPaths = new TreeSet<>();
		for (PathChange change : changes) {
			changedPaths.add(change.oldPath());
			changedPaths.add(change.newPath());
		}
		changedPaths.remove("");
		String trigger = triggerMatch(changedPaths, fullSuiteTriggers == null ? List.of() : fullSuiteTriggers);
		if (trigger != null) return new SourceChanges(Set.of(), changedPaths, Set.of(),
				"Changed path matches full-suite trigger: " + trigger);

		Set<String> changedClasses = new TreeSet<>();
		Set<String> changedTestContainers = new TreeSet<>();
		Set<String> headContainers = new TreeSet<>();
		headTests.forEach(test -> headContainers.add(test.test().className()));
		var unresolved = new TreeMap<String, String>();
		for (String path : changedPaths)
		{
			String unsafe = classify(path, changedClasses, changedTestContainers, headContainers);
			if (unsafe != null) unresolved.put(path, unsafe);
		}
		for (PathChange change : changes)
		{
			if (change.rename() && (isProduction(change.oldPath()) != isProduction(change.newPath())))
				unresolved.putIfAbsent(change.oldPath(), "Ambiguous production rename/move: " + change.oldPath() + " -> " + change.newPath());
		}
		return new SourceChanges(changedClasses, changedPaths, changedTestContainers,
				unresolved.isEmpty() ? null : unresolved.firstEntry().getValue());
	}

	private String classify(String path, Set<String> classes, Set<String> testContainers, Set<String> headContainers)
	{
		if (isResource(path)) return "Unmodelled resource requires full suite: " + path;
		if (isUnder(path, "src/test/java/"))
		{
			String identity = sourceIdentity(path, "src/test/java/");
			if (identity == null) return "Ambiguous test source path: " + path;
			testContainers.add(identity);
			return SchemaTestSelector.intersects(headContainers, Set.of(identity)) ? null
					: "Unresolved test source has no inventoried test family; full suite required: " + path;
		}
		if (isProduction(path))
		{
			String identity = productionIdentity(path);
			if (identity == null) return "Ambiguous production source path: " + path;
			classes.add(identity);
			return null;
		}
		String name = path.substring(path.lastIndexOf('/') + 1);
		if (Set.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
				"gradle.properties", "gradlew", "gradlew.bat", "mvnw", "mvnw.cmd").contains(name)
				|| hasRoot(path, "gradle/") || hasRoot(path, ".mvn/"))
			return "Unmodelled build input requires full suite: " + path;
		if (path.endsWith(".kt") || path.endsWith(".groovy") || path.endsWith(".scala"))
			return "Unsupported source requires full suite: " + path;
		return "Unclassified input requires full suite: " + path;
	}

	private static boolean isProduction(String path)
	{
		return !isResource(path) && (isUnder(path, "src/main/java/") || isUnder(path, "src/main/groovy/")
				|| isUnder(path, "src/main/kotlin/"));
	}
	private static String productionIdentity(String path)
	{
		for (String marker : List.of("src/main/java/", "src/main/groovy/", "src/main/kotlin/"))
			if (hasRoot(path, marker)) return sourceIdentity(path, marker);
		return null;
	}
	private static boolean hasRoot(String path, String marker) { return path.startsWith(marker) || path.contains("/" + marker); }
	private static boolean isUnder(String path, String marker) { return path.endsWith(".java") && hasRoot(path, marker); }
	private static boolean isResource(String path) { return path.matches("(?:.*/)?src/(?:[^/]+/)?resources/.*"); }
	private static String sourceIdentity(String path, String marker)
	{
		int start = path.indexOf(marker) + marker.length();
		if (start < marker.length() || start >= path.length() - 5) return null;
		String relative = path.substring(start, path.length() - 5);
		String[] parts = relative.split("/", -1);
		if (parts.length == 0) return null;
		for (String part : parts)
			if (part.isEmpty() || !Character.isJavaIdentifierStart(part.charAt(0))
					|| part.substring(1).codePoints().anyMatch(c -> !Character.isJavaIdentifierPart(c))) return null;
		return String.join(".", parts);
	}

	private static void parseChanges(String output, List<PathChange> target)
	{
		for (String line : output.split("\\R"))
		{
			if (line.isBlank()) continue;
			String[] fields = line.split("\\t", -1);
			if (fields.length < 2 || fields[0].isBlank()) throw new IllegalArgumentException("Malformed git name-status output");
			char status = fields[0].charAt(0);
			if (status != 'A' && status != 'M' && status != 'D' && status != 'R')
				throw new IllegalArgumentException("Ambiguous git change status: " + fields[0]);
			if (status == 'R')
			{
				if (fields.length != 3) throw new IllegalArgumentException("Malformed git rename output");
				target.add(new PathChange(status, fields[1], fields[2]));
			}
			else
			{
				if (fields.length != 2) throw new IllegalArgumentException("Malformed git change output");
				target.add(new PathChange(status, fields[1], fields[1]));
			}
		}
	}

	private static String triggerMatch(Set<String> paths, List<String> triggers)
	{
		try
		{
			for (String pattern : triggers)
			{
				PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
				for (String path : paths) if (matcher.matches(Paths.get(path))) return path + " (pattern: " + pattern + ")";
			}
			return null;
		}
		catch (InvalidPathException | java.util.regex.PatternSyntaxException e)
		{
			throw new IllegalArgumentException("Invalid full-suite trigger or changed path", e);
		}
	}

	private static String safeMessage(RuntimeException e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

	private record PathChange(char status, String oldPath, String newPath)
	{
		boolean rename() { return status == 'R'; }
	}

}
