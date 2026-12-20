// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.io.FileWriter;
import java.util.List;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;

import com.google.gson.GsonBuilder;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionResult;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionStatus;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectorFlow;
import com.sap.oss.smarttestpicker.selector.SelectionContext;
import com.sap.oss.smarttestpicker.selector.SelectionOutput;

/** Shared thin explicit-PR boundary for all Maven selector goals. */
final class MavenExplicitPrSelection
{
	private MavenExplicitPrSelection() {}

	static void invalidate(File selected, List<MavenProject> projects) throws MojoExecutionException {
		try {
			java.nio.file.Files.deleteIfExists(selected.toPath());
			java.nio.file.Files.deleteIfExists(new File(selected.getParentFile(), "explicit-pr-selection-result.json").toPath());
			for (MavenProject project : projects) {
				File directory = new File(project.getBuild().getDirectory());
				java.nio.file.Files.deleteIfExists(new File(directory, "selected-tests-surefire.txt").toPath());
				File filters = new File(directory, "stp");
				File[] previous = filters.listFiles((parent, name) -> name.startsWith("selected-") && name.endsWith(".includes"));
				if (previous != null) for (File filter : previous) java.nio.file.Files.deleteIfExists(filter.toPath());
			}
		} catch (java.io.IOException failure) {
			throw new MojoExecutionException("Cannot invalidate previous test selection", failure);
		}
	}

	static ExplicitPrSelectionResult run(List<MavenProject> projects, File projectDir, File map,
			File inventoryFile, File reportFile, String integration, String base, String head,
			int maxDistance, List<String> triggers, MavenExecutableSelection executable, Log log) throws MojoExecutionException
	{
		if (integration == null || integration.isBlank() || base == null || base.isBlank() || head == null || head.isBlank())
			throw new MojoExecutionException("Selection requires smartTestPicker.integrationRevision, "
					+ "smartTestPicker.prBaseRevision, and smartTestPicker.prHeadRevision");
		ExplicitPrSelectionResult result;
		try {
			if (map == null || !map.isFile()) throw new IllegalArgumentException("Coverage map not found");
			int schema = ExplicitPrSelectorFlow.schemaVersion(map.toPath());
			if (schema != 3) throw new IllegalArgumentException("Unsupported coverage schema: " + schema + "; only 3 is supported");
			new com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec().write(inventoryFile, executable.inventory(head));
			result = select(map, inventoryFile, projectDir, integration, base, head, maxDistance,
					triggers == null ? List.of() : triggers);
		} catch (Exception failure) {
			try { java.nio.file.Files.deleteIfExists(inventoryFile.toPath()); } catch (java.io.IOException cleanup) { failure.addSuppressed(cleanup); }
			result = ExplicitPrSelectionResult.failure(ExplicitPrSelectionStatus.ERROR,
					"Explicit PR selection failed: " + failure.getMessage());
		}

		try
		{
			File parent = reportFile.getParentFile(); if (parent != null) parent.mkdirs();
			try (FileWriter writer = new FileWriter(reportFile))
			{
				new GsonBuilder().setPrettyPrinting().create().toJson(report(result), writer);
			}
		}
		catch (Exception failure) { throw new MojoExecutionException("Cannot write explicit PR result", failure); }
		log.info("[SmartTestPicker] Explicit PR status: " + result.status() + " — " + result.reason());
		if (result.output().isPresent()) {
			try { executable.route(result.output().orElseThrow()); }
			catch (Exception failure) { throw new MojoExecutionException("Cannot route executable selection: " + failure.getMessage(), failure); }
		}
		return result;
	}

	static ExplicitPrSelectionResult select(File map, File inventoryFile, File projectDir, String integration,
			String base, String head, int maxDistance, List<String> triggers) throws Exception
	{
		return new ExplicitPrSelectorFlow().selectFiles(map, inventoryFile, projectDir, integration, base, head,
				maxDistance, triggers);
	}

	static Report report(ExplicitPrSelectionResult result)
	{
		SelectionOutput output = result.output().orElse(null);
		SelectionContext context = result.context().orElse(null);
		if (result.executableContext().isPresent()) {
			var value = result.executableContext().orElseThrow();
			return new Report(result.status().name(), result.reason(), output, value.map().revision().value(),
					value.headRevision(), value.changedPaths(), value.changedClasses());
		}
		return new Report(result.status().name(), result.reason(), output,
				context == null ? null : context.revision().value(), context == null ? null : context.headRevision(),
				context == null ? null : context.changedPaths(), context == null ? null : context.changedClasses());
	}

	record Report(String status, String reason, SelectionOutput selectionOutput, String mapRevision,
			String headRevision, java.util.Set<String> changedPaths, java.util.Set<String> changedClasses) {}
}
