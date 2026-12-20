// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.tasks.testing.Test;

final class AsmCoverageCollectorBackend implements GradleCoverageCollectorBackend {
	private final FileCollection agent;

	AsmCoverageCollectorBackend(FileCollection agent) {
		this.agent = agent;
	}

	@Override public CoverageCollectorType type() { return CoverageCollectorType.ASM; }

	@Override public CollectorCapabilities capabilities() {
		return new CollectorCapabilities(true, true, true, true);
	}

	@Override
	public void configure(Project project, SmartTestPickerExtension extension, Test test, Task mappingTask,
			String executionTarget) {
		test.systemProperty(StpCollectorSelection.PROPERTY, StpCollectorSelection.ASM.name());
		test.systemProperty(StpCollectorSelection.ACTIVATION_PROPERTY, "true");
		String taskSegment = safe(test.getPath());
		String shard = extension.getShardId().getOrElse("gradle:" + test.getPath());
		String shardSegment = safe(shard);
		var outputDir = project.getLayout().getBuildDirectory().dir("stp/coverage/" + taskSegment + "/" + shardSegment);

		var fragment = outputDir.map(dir -> dir.file("fragment.json"));
		var diagnostic = outputDir.map(dir -> dir.file("agent-diagnostic.json"));
		test.doFirst(ignored -> {
			outputDir.get().getAsFile().mkdirs();
			deleteStale(fragment.get().getAsFile(), "fragment");
			deleteStale(diagnostic.get().getAsFile(), "diagnostic");
		});
		var revision = extension.getRevision();
		String taskPath = test.getPath();
		java.io.File assignment = project.getRootProject().file(extension.getExecutableAssignmentFile().get());
		test.doLast(ignored -> GradleAsmFinalization.verify(taskPath, revision.get(), shard, executionTarget,
				assignment, fragment.get().getAsFile(), diagnostic.get().getAsFile()));

		AsmAgentArgumentProvider arguments = project.getObjects().newInstance(AsmAgentArgumentProvider.class);
		arguments.getAgentClasspath().from(agent);
		arguments.getFragmentOutput().set(fragment);
		arguments.getDiagnosticOutput().set(diagnostic);
		arguments.getRevision().set(extension.getRevision());
		arguments.getShardId().set(shard);
		arguments.getSchemaVersion().set(extension.getRuntimeSchemaVersion());
		arguments.getExecutionTarget().set(executionTarget);
		arguments.getRunId().set("gradle:" + test.getPath() + ":" + shard);
		arguments.getIncludes().set(extension.getCoverageIncludes());
		arguments.getExcludes().set(extension.getCoverageExcludes());
		{
			arguments.getProductionSourcesFile().set(outputDir.map(dir -> dir.file("asm-production-sources.txt")));
			arguments.getTestTaskPath().set(test.getPath());
			arguments.getRuntimeSources().from(test.getClasspath());
			arguments.getTestOutputs().from(test.getTestClassesDirs());
			for (Project owner : project.getRootProject().getAllprojects()) {
				if (!owner.getPlugins().hasPlugin("java")) continue;
				var sourceSets = owner.getExtensions().getByType(org.gradle.api.plugins.JavaPluginExtension.class).getSourceSets();
				arguments.getProductionCandidates().from(sourceSets.getByName("main").getOutput().getClassesDirs());
				arguments.getProductionCandidates().from(owner.getTasks().named("jar", org.gradle.api.tasks.bundling.Jar.class)
						.flatMap(org.gradle.api.tasks.bundling.Jar::getArchiveFile));
				sourceSets.stream().filter(source -> !source.getName().equals("main")).forEach(source ->
						arguments.getTestOutputs().from(source.getOutput().getClassesDirs()));
			}
		}
		test.getJvmArgumentProviders().add(arguments);
		GradleMappingExecution.preparation(test).scope = arguments;
		project.getLogger().lifecycle("Smart Test Picker coverage collector: ASM");
	}

	static void deleteStale(java.io.File file, String kind) {
		try {
			java.nio.file.Files.deleteIfExists(file.toPath());
		} catch (java.io.IOException failure) {
			throw new GradleException("Cannot invalidate stale ASM " + kind + " output: " + file, failure);
		}
	}

	static String safe(String value) {
		String safe = value.replaceAll("[^A-Za-z0-9._-]", "_");
		return safe.isBlank() ? "default" : safe;
	}
}
