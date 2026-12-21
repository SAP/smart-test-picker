// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.apache.maven.project.MavenProject;
import org.apache.maven.plugin.logging.Log;

import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventory;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import com.sap.oss.smarttestpicker.selector.HeadTestInventory;
import com.sap.oss.smarttestpicker.selector.WorkspaceRevisionVerifier;

/** Shared Maven adapter around the build-tool-neutral JUnit discovery producer. */
final class MavenHeadTestInventory {
	private MavenHeadTestInventory() {}

	static boolean generateExecutable(List<MavenProject> projects, File output, File reactorRoot,
			String revision, String executionType, String executionId, String profile, String testFilter,
			MavenProviderSelection selection, Log log) {
		try {
			revision = WorkspaceRevisionVerifier.requireHead(reactorRoot, revision);
			var resolver = new MavenExecutionTargetResolver();
			List<ExecutableTestIdentity> discovered = new ArrayList<>();
			boolean discoveredTarget = false;
			for (MavenProject project : projects) {
				if ("pom".equals(project.getPackaging()) || declaresTestsSkipped(project)) continue;
				File root = new File(project.getBuild().getTestOutputDirectory());
				if (!root.isDirectory()) continue;
				discoveredTarget = true;
				var target = resolver.resolve(reactorRoot, project, executionType, executionId, profile);
				HeadTestInventory inventory = HeadTestInventory.from(discoverExecutableTests(project,
						executionType, executionId, target.toString(), testFilter, selection));
				log.info("[SmartTestPicker] Module " + target + ": " + inventory.runnableTests().size()
						+ " logical JUnit tests");
				for (TestIdentity identity : inventory.runnableTests())
					discovered.add(new ExecutableTestIdentity(target, identity));
			}
			if (!discoveredTarget) throw new IllegalStateException("No compiled Maven test output is available");
			if (new java.util.HashSet<>(discovered).size() != discovered.size())
				throw new IllegalStateException("Duplicate executable Maven test identity produced at inventory boundary");
			ExecutableHeadTestInventory inventory = ExecutableHeadTestInventory.atRevision(revision, discovered);
			new ExecutableHeadTestInventoryCodec().write(output, inventory);
			log.info("[SmartTestPicker] Discovered " + inventory.runnableTests().size() + " executable JUnit tests");
			return true;
		} catch (Exception failure) {
			try { Files.deleteIfExists(output.toPath()); } catch (Exception ignored) { }
			log.error("[SmartTestPicker] Executable head inventory discovery failed", failure);
			return false;
		}
	}

	private static boolean ownedByTestOutput(Path testOutput, TestIdentity identity) {
		return Files.isRegularFile(testOutput.resolve(identity.className().replace('.', File.separatorChar) + ".class"));
	}

	static java.util.Set<TestIdentity> discoverExecutableTests(MavenProject project, String provider,
			String execution, String target, String testFilter, MavenProviderSelection selection) throws Exception {
		if (declaresTestsSkipped(project)) return java.util.Set.of();
		Path root = Path.of(project.getBuild().getTestOutputDirectory());
		if (Files.isDirectory(root)) {
			try (var files = Files.walk(root)) {
				if (files.noneMatch(path -> Files.isRegularFile(path) && path.toString().endsWith(".class")))
					return java.util.Set.of();
			}
		}
		var tests = selection.discover(project, provider, execution, target).stream()
				.filter(identity -> ownedByTestOutput(root, identity));
		if (testFilter != null && !testFilter.isBlank()) tests = tests.filter(MavenSurefireTestFilter.parse(testFilter));
		return tests.collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
	}

	private static boolean declaresTestsSkipped(MavenProject project) {
		var properties = project.getProperties();
		return Boolean.parseBoolean(properties.getProperty("skipTests"))
				|| Boolean.parseBoolean(properties.getProperty("maven.test.skip"));
	}
}
