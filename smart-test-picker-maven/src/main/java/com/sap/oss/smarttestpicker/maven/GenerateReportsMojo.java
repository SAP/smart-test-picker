// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import com.sap.oss.smarttestpicker.engine.ExecToXmlEngine;


/**
 * Maven Mojo that converts per-test JaCoCo {@code .exec} files into XML reports.
 *
 * <p>Equivalent of the Gradle {@code generateSmartReports} task.
 * Scans for {@code session_*.exec} files produced by the per-test JaCoCo
 * instrumentation and generates one XML report per test.</p>
 *
 * <p>Usage: {@code mvn smart-test-picker:generate-reports}</p>
 */
@Mojo(name = "generate-reports", defaultPhase = LifecyclePhase.VERIFY)
public class GenerateReportsMojo extends AbstractMojo
{
	/** Choose ASM or JACOCO for explicitly activated collection. Default: {@code ASM} for schema 3, {@code JACOCO} for legacy schemas. */
	@Parameter(property = "smartTestPicker.coverageCollector")
	private String coverageCollector;

	/** Directory containing per-test {@code session_*.exec} files. <p>Default: {@code ${project.build.directory}/jacoco}.</p>
	 */
	@Parameter(defaultValue = "${project.build.directory}/jacoco", required = true)
	private File execDir;

	/** Compiled production classes directory. <p>Default: {@code ${project.build.outputDirectory}}.</p>
	 */
	@Parameter(defaultValue = "${project.build.outputDirectory}", required = true)
	private File classesDir;

	/** Projects participating in the active Maven reactor. */
	@Parameter(defaultValue = "${reactorProjects}", readonly = true, required = true)
	private List<MavenProject> reactorProjects;
	@Parameter(defaultValue = "${session}", readonly = true)
	private org.apache.maven.execution.MavenSession session;
	/** Coverage schema version; only executable schema 3 is supported. Default: {@code 3}. */
	@Parameter(defaultValue = "3", property = "smartTestPicker.schemaVersion")
	private int schemaVersion = 3;

	/** Source directory for source file references in XML reports. <p>Default: {@code ${project.basedir}/src/main/java}.</p>
	 */
	@Parameter(defaultValue = "${project.basedir}/src/main/java")
	private File sourceDir;

	/** Output directory for generated XML reports. <p>Default: {@code ${project.build.directory}/jacoco-xml}.</p>
	 */
	@Parameter(defaultValue = "${project.build.directory}/jacoco-xml", required = true)
	private File reportDir;

	/** Number of parallel threads for report generation. <p>Default: {@code 0}.</p>
	 */
	@Parameter(defaultValue = "0", property = "smartTestPicker.threads")
	private int threads;

	@Override
	public void execute() throws MojoExecutionException
	{
		if (schemaVersion != 3) throw new MojoExecutionException("Unsupported coverage schema: " + schemaVersion + "; only 3 is supported");
		if (MavenCollectorDefaults.resolve(coverageCollector, schemaVersion)
				== com.sap.oss.smarttestpicker.StpCollectorSelection.ASM) {
			getLog().info("[SmartTestPicker] ASM mapping does not require JaCoCo XML reports");
			return;
		}
		if (!execDir.exists())
		{
			getLog().warn("[SmartTestPicker] Exec directory not found: " + execDir.getAbsolutePath()
					+ " — run tests with JaCoCo agent first");
			return;
		}

		List<File> reactorClassesDirs;
		try {
			reactorClassesDirs = MavenAsmScope.productionSources(session, reactorProjects).stream().map(java.nio.file.Path::toFile)
					.filter(File::exists).toList();
		} catch (Exception failure) {
			throw new MojoExecutionException("Cannot resolve JaCoCo reactor production sources", failure);
		}
		if (reactorClassesDirs.isEmpty())
		{
			getLog().warn("[SmartTestPicker] No compiled production classes directories found in the active Maven reactor");
			return;
		}

		int threadCount = threads > 0 ? threads : Runtime.getRuntime().availableProcessors();

		try
		{
			new ExecToXmlEngine().generateReports(
					execDir, reactorClassesDirs, sourceDir, reportDir,
						new MavenEngineLogger(getLog()), threadCount,
						(dir, name) -> name.startsWith("session_") && name.endsWith(".exec"));
		}
		catch (IOException e)
		{
			throw new MojoExecutionException("Failed to generate XML reports from exec files", e);
		}
	}

	private List<File> reactorClassesDirectories()
	{
		LinkedHashSet<File> directories = new LinkedHashSet<>();
		if (reactorProjects != null)
		{
			for (MavenProject reactorProject : reactorProjects)
			{
				if (reactorProject.getBuild() != null && reactorProject.getBuild().getOutputDirectory() != null)
				{
					File outputDirectory = new File(reactorProject.getBuild().getOutputDirectory());
					if (outputDirectory.isDirectory())
					{
						directories.add(outputDirectory);
					}
				}
			}
		}
		if (classesDir != null && classesDir.isDirectory())
		{
			directories.add(classesDir);
		}
		return List.copyOf(directories);
	}
}
