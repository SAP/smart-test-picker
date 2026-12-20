// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Frozen revision diff and conservative source classification, independent of coverage formats. */
final class FrozenRevisionChanges
{
	SourceChanges explicitChanges(File projectDir, SelectionRevisionInterval interval, List<String> triggers)
	{
		try {
		List<PathChange> changes = new ArrayList<>();
		parseChanges(new GitRevisionAccess(projectDir).output("diff", "--name-status", "--find-renames",
				interval.effectiveBaseRevision() + ".." + interval.effectiveHeadRevision()), changes);
		return analyzePaths(changes, triggers == null ? List.of() : triggers);
		} catch (RuntimeException failure) {
			return new SourceChanges(Set.of(), Set.of(), Set.of(), "Unsafe selector analysis: " + safeMessage(failure));
		}
	}

	record SourceChanges(Set<String> changedClasses, Set<String> changedPaths,
			Set<String> changedTestContainers, String unsafeReason) {}

	private SourceChanges analyzePaths(List<PathChange> changes, List<String> fullSuiteTriggers)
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
		for (PathChange change : changes)
		{
			String unsafe = classify(change, changedClasses, changedTestContainers);
			if (unsafe != null) return new SourceChanges(changedClasses, changedPaths, changedTestContainers, unsafe);
		}
		return new SourceChanges(changedClasses, changedPaths, changedTestContainers, null);
	}

	private String classify(PathChange change, Set<String> classes, Set<String> testContainers)
	{
		for (String path : change.paths())
		{
			if (isUnder(path, "src/test/java/"))
			{
				String identity = sourceIdentity(path, "src/test/java/");
				if (identity == null) return "Ambiguous test source path: " + path;
				testContainers.add(identity);
			}
			else if (isProduction(path))
			{
				String identity = productionIdentity(path);
				if (identity == null) return "Ambiguous production source path: " + path;
				classes.add(identity);
			}
		}
		if (change.rename() && (isProduction(change.oldPath()) != isProduction(change.newPath())))
			return "Ambiguous production rename/move: " + change.oldPath() + " -> " + change.newPath();
		return null;
	}

	private static boolean isProduction(String path)
	{
		if (!path.endsWith(".java")) return false;
		if (path.contains("src/main/java/") || path.contains("src/main/groovy/") || path.contains("src/main/kotlin/")) return true;
		int source = path.indexOf("/src/");
		if (source < 0) return false;
		String relative = path.substring(source + 5);
		return !relative.startsWith("test/") && !relative.startsWith("testsrc/");
	}
	private static String productionIdentity(String path)
	{
		for (String marker : List.of("src/main/java/", "src/main/groovy/", "src/main/kotlin/"))
			if (path.contains(marker)) return sourceIdentity(path, marker);
		int source = path.indexOf("/src/");
		return source < 0 ? null : sourceIdentity(path, "/src/");
	}
	private static boolean isUnder(String path, String marker) { return path.endsWith(".java") && path.contains(marker); }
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
		Set<String> paths() { return new LinkedHashSet<>(List.of(oldPath, newPath)); }
	}

}

