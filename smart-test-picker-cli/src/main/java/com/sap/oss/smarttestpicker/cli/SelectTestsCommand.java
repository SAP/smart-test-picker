// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.cli;

import com.sap.oss.smarttestpicker.engine.FileUtils;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import com.google.gson.GsonBuilder;

import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionResult;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionStatus;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectorFlow;
import com.sap.oss.smarttestpicker.selector.SelectionOutput;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;


/**
 * Selects executable tests using a published schema-v3 map and frozen PR revisions.
 * Output is structured JSON; callers must check its status before execution.
 */
@Command(
		name = "select-tests",
		mixinStandardHelpOptions = true,
		description = "Select executable tests from a published schema-v3 map and frozen PR revisions"
)
public class SelectTestsCommand implements Callable<Integer>
{

	@Option(names = "--map",
			description = "Published schema-v3 coverage map (required).")
	private File mapFile;

	@Option(names = "--project-dir",
			description = "Project root directory for git commands (default: current dir)")
	private File projectDir;

	@Option(names = "--output", required = true,
			description = "Output file for selected tests")
	private File output;

	@Option(names = "--format", defaultValue = "json",
			description = "Output format: json (the only supported format)")
	private String format;

	@Option(names = "--max-commit-distance", defaultValue = "500",
			description = "Max commits before coverage map is considered stale (default: 500)")
	private int maxCommitDistance;

	@Option(names = "--full-suite-trigger",
			description = "Glob pattern that forces full suite when matched (repeatable)")
	private List<String> fullSuiteTriggers = new ArrayList<>();

	@Option(names = "--head-inventory",
			description = "Revision-bound executable head test inventory JSON (required)")
	private File headInventoryFile;

	@Option(names = "--integration-revision",
			description = "Frozen full integration commit ID (required)")
	private String integrationRevision;

	@Option(names = "--pr-base-revision",
			description = "Frozen full PR base commit ID (required)")
	private String prBaseRevision;

	@Option(names = "--pr-head-revision",
			description = "Frozen full PR head commit ID (required)")
	private String prHeadRevision;

	@Override
	public Integer call()
	{
		if (projectDir == null)
		{
			projectDir = new File(System.getProperty("user.dir"));
		}

		try {
			java.nio.file.Files.deleteIfExists(output.toPath());
		} catch (IOException failure) {
			System.err.println("Cannot invalidate previous selection: " + failure.getMessage());
			return 1;
		}
		ConsoleLogger logger = new ConsoleLogger();
		if (integrationRevision == null || prBaseRevision == null || prHeadRevision == null)
		{
			System.err.println("Explicit PR mode requires --integration-revision, --pr-base-revision,"
					+ " and --pr-head-revision");
			return 2;
		}
		if (mapFile == null || headInventoryFile == null)
		{
			System.err.println("Explicit PR mode requires --map and --head-inventory");
			return 2;
		}
		if (!"json".equalsIgnoreCase(format))
		{
			System.err.println("Explicit PR mode requires --format json");
			return 2;
		}

		return selectExplicitPr(logger);
	}

	private int selectExplicitPr(ConsoleLogger logger)
	{
		ExplicitPrSelectionResult result;
		try
		{
			result = new ExplicitPrSelectorFlow().selectFiles(mapFile, headInventoryFile, projectDir,
					integrationRevision, prBaseRevision, prHeadRevision, maxCommitDistance, fullSuiteTriggers);
		}
		catch (RuntimeException e)
		{
			result = ExplicitPrSelectionResult.failure(ExplicitPrSelectionStatus.ERROR,
					"Explicit PR selection failed: " + safeMessage(e));
		}

		ExplicitPrCliOutput outputResult = ExplicitPrCliOutput.from(result);
		logger.info("Status:  {}", outputResult.status());
		logger.info("Reason:  {}", outputResult.reason());
		try
		{
			FileUtils.ensureParentDirExists(output);
			try (FileWriter writer = new FileWriter(output))
			{
				var gson = new GsonBuilder().setPrettyPrinting().create();
				gson.toJson(outputResult, writer);
			}
			return 0;
		}
		catch (IOException e)
		{
			System.err.println("Error writing output: " + e.getMessage());
			return 1;
		}
	}

	private static String safeMessage(Exception e)
	{
		return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
	}

	private record ExplicitPrCliOutput(String status, String reason, SelectionOutput selectionOutput)
	{
		private static ExplicitPrCliOutput from(ExplicitPrSelectionResult result)
		{
			if (result.status() == ExplicitPrSelectionStatus.SELECTION_RESULT)
			{
				SelectionOutput selection = result.output().orElseThrow();
				return new ExplicitPrCliOutput(selection.getStatus(), selection.getReason(), selection);
			}
			return new ExplicitPrCliOutput(result.status().name(), result.reason(), null);
		}
	}

}
