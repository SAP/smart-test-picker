// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import com.sap.oss.smarttestpicker.engine.FileUtils;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.List;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import com.sap.oss.smarttestpicker.selector.SelectionOutput;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionResult;
import com.sap.oss.smarttestpicker.selector.ExplicitPrSelectionStatus;


/**
 * All-in-one aggregator Mojo for smart test selection on Maven multi-module projects.
 *
 * <p>For schema-v3 explicit PR selection, discovers executable provider targets, delegates the
 * decision to common, and runs the selected methods through the in-process verify lifecycle.
 * It does not collect or merge a replacement coverage map.</p>
 *
 * <p>Requires a published executable map and frozen integration, PR base and PR head revisions.</p>
 */
@Mojo(name = "smart-test", aggregator = true, requiresProject = true,
		requiresDependencyResolution = ResolutionScope.TEST)
public class SmartTestMojo extends AbstractMojo
{
	@Parameter(defaultValue = "${session}", readonly = true, required = true) private org.apache.maven.execution.MavenSession session;
	@org.apache.maven.plugins.annotations.Component private org.apache.maven.plugin.MavenPluginManager pluginManager;
	@org.apache.maven.plugins.annotations.Component private org.apache.maven.lifecycle.internal.LifecycleExecutionPlanCalculator executionPlans;
	@org.apache.maven.plugins.annotations.Component private org.eclipse.aether.RepositorySystem repositorySystem;
	@org.apache.maven.plugins.annotations.Component private org.apache.maven.lifecycle.internal.LifecycleStarter lifecycleStarter;

	@Parameter(defaultValue = "${project}", readonly = true, required = true)
	private MavenProject project;

	@Parameter(defaultValue = "${reactorProjects}", readonly = true, required = true)
	private List<MavenProject> reactorProjects;

	/** Maximum accepted distance from map revision to head before conservative full-suite selection. Default: {@code 500}. */
	@Parameter(defaultValue = "500", property = "smartTestPicker.maxCommitDistance")
	private int maxCommitDistance;

	/** File glob patterns whose changed paths force a full test suite. Default: {@code unset (no triggers)}. */
	@Parameter(property = "smartTestPicker.fullSuiteTriggers")
	private List<String> fullSuiteTriggers;

	/** Expand selection to whole test classes instead of individual methods. Default: {@code false}. */
	@Parameter(defaultValue = "false", property = "smartTestPicker.classLevelSelection")
	private boolean classLevelSelection;

	/** Remote store base URL; the transport stores coverage-map bytes by base branch. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.remoteUrl")
	private String remoteUrl;

	/** HTTP Basic Auth username for the remote store. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.remoteUser")
	private String remoteUser;

	/** HTTP Basic Auth password for the remote store; supply credentials externally rather than in source. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.remotePassword")
	private String remotePassword;

	/** Spring profiles forwarded to the managed test execution. Default: {@code unset}. */
	@Parameter(property = "spring.profiles.active")
	private String springProfiles;
	/** Frozen full integration commit for explicit PR selection; supply all three explicit revisions together. Default: {@code unset; explicit PR mode is disabled unless configured}. */
	@Parameter(property = "smartTestPicker.integrationRevision") private String integrationRevision;
	/** Frozen full PR base commit for explicit PR selection. Default: {@code unset; required with explicit PR selection}. */
	@Parameter(property = "smartTestPicker.prBaseRevision") private String prBaseRevision;
	/** Expected full head revision for inventory or explicit PR selection. Default: {@code unset; inventory uses checked-out HEAD, explicit selection requires a full commit}. */
	@Parameter(property = "smartTestPicker.prHeadRevision") private String prHeadRevision;

	private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

	@Override
	public void execute() throws MojoExecutionException
	{
		MavenProject root = findExecutionRoot();
		File rootTarget = new File(root.getBuild().getDirectory());
		MavenExplicitPrSelection.invalidate(new File(rootTarget, "selected-tests.json"), reactorProjects);
		File coverageMapFile = new File(rootTarget, "test-coverage-map.json");

		File headTestInventoryFile = new File(rootTarget, "head-test-inventory.json");
		var executableSelection = new MavenExecutableSelection(root.getBasedir(), reactorProjects,
				new MavenProviderSelection(session, pluginManager, executionPlans, repositorySystem, getLog()::debug), session);
		SelectionOutput output;
		ExplicitPrSelectionResult explicit = MavenExplicitPrSelection.run(reactorProjects, root.getBasedir(),
				coverageMapFile, headTestInventoryFile, new File(rootTarget, "explicit-pr-selection-result.json"),
				integrationRevision, prBaseRevision, prHeadRevision, maxCommitDistance, fullSuiteTriggers, executableSelection, getLog());
		if (explicit.status() == ExplicitPrSelectionStatus.ERROR) throw new MojoExecutionException(explicit.reason());
		if (explicit.status() == ExplicitPrSelectionStatus.BASE_OUT_OF_DATE)
		{
			getLog().warn("[SmartTestPicker] PR base is out of date — no selective execution performed");
			return;
		}
		output = explicit.output().orElseThrow();
		getLog().info("[SmartTestPicker] Status: " + output.getStatus() + " — " + output.getReason());

		// Write selected-tests.json to root
		File selectedTestsFile = new File(rootTarget, "selected-tests.json");
		writeJson(selectedTestsFile, output);

		try { executableSelection.verify(lifecycleStarter, output); }
		catch (RuntimeException failure) { throw new MojoExecutionException("Selected Maven execution failed", failure); }
	}

	private void writeJson(File file, Object data) throws MojoExecutionException
	{
		FileUtils.ensureParentDirExists(file);
		try (FileWriter writer = new FileWriter(file))
		{
			gson.toJson(data, writer);
		}
		catch (IOException e)
		{
			throw new MojoExecutionException("Failed to write " + file.getName(), e);
		}
	}

	/** Returns the reactor root project, falling back to the current project if none is marked as execution root. */
	private MavenProject findExecutionRoot()
	{
		for (MavenProject p : reactorProjects)
		{
			if (p.isExecutionRoot())
			{
				return p;
			}
		}
		return project;
	}
}
