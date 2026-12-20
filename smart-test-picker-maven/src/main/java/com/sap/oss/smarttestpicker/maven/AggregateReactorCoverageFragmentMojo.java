// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.SetupScope;
import com.sap.oss.smarttestpicker.coverage.model.ShardId;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.BuildTool;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageFragment;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableShardAssignment;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableShardAssignmentCodec;
import com.sap.oss.smarttestpicker.coverage.ExecutableCoverageFragmentQualifier;
import com.sap.oss.smarttestpicker.coverage.validation.ExecutableCoverageMapValidator;
import com.sap.oss.smarttestpicker.coverage.validation.ExecutableFragmentAssignmentValidator;

/** Validates target-local executable results and produces one shard result. */
@Mojo(name = "aggregate-reactor-coverage-fragment", aggregator = true,
		defaultPhase = LifecyclePhase.VERIFY, requiresDependencyResolution = ResolutionScope.TEST)
public final class AggregateReactorCoverageFragmentMojo extends AbstractMojo {
	@Parameter(defaultValue = "${project}", readonly = true, required = true) private MavenProject project;
	@Parameter(defaultValue = "${reactorProjects}", readonly = true, required = true)
	private List<MavenProject> reactorProjects;
	/** Exact source revision to which the assignment and fragment must be bound. Default: {@code unset; required for mapping}. */
	@Parameter(property = "smartTestPicker.revision", required = true) private String revision;
	/** Shard identifier that must match the assignment and all collected fragments. Default: {@code unset; required for mapping}. */
	@Parameter(property = "smartTestPicker.shardId", required = true) private String shardId;
	/** Legacy test-target label or execution target supplied by orchestration. Default: {@code test}. */
	@Parameter(defaultValue = "test", property = "smartTestPicker.testTarget") private String testTarget;
	/** Accepted coverage fragment output path; not a published coverage map. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.fragmentOutput", required = true) private File fragmentOutput;
	/** Execution-evidence output path, separate from the coverage fragment. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.evidenceOutput", required = true) private File evidenceOutput;
	/** Revision-bound executable shard assignment used for aggregation accounting. Default: {@code ${env.STP_MAPPING_TESTS_FILE}}. */
	@Parameter(defaultValue = "${env.STP_MAPPING_TESTS_FILE}", property = "smartTestPicker.testsFile") private File shardAssignments;
	/** Coverage schema version; only executable schema 3 is supported. Default: {@code 3}. */
	@Parameter(defaultValue = "3", property = "smartTestPicker.schemaVersion", required = true) private int schemaVersion = 3;

	@Override public void execute() throws MojoExecutionException {
		invalidateFinals();
		if (schemaVersion != 3) throw new MojoExecutionException("Unsupported coverage schema: " + schemaVersion + "; only 3 is supported");
		validateParameters();
		invalidateFinals();
		try {
			aggregateExecutable();
		} catch (Exception failure) {
			invalidateFinals();
			throw failure instanceof MojoExecutionException mojo ? mojo
					: new MojoExecutionException("Maven reactor coverage aggregation failed: " + failure.getMessage(), failure);
		}
	}

	private void aggregateExecutable() throws Exception {
		ExecutableShardAssignment assignment = new ExecutableShardAssignmentCodec().deserialize(Files.readAllBytes(shardAssignments.toPath()));
		if (!revision.equals(assignment.revision().value())) throw new IllegalStateException("Executable assignment revision mismatch");
		if (!shardId.equals(assignment.shardId().value())) throw new IllegalStateException("Executable assignment shardId mismatch");
		MavenProject root = reactorProjects.stream().filter(MavenProject::isExecutionRoot).findFirst()
				.orElseGet(() -> project.isExecutionRoot() ? project : null);
		if (root == null || root.getBasedir() == null) throw new IllegalStateException("Cannot determine the Maven execution root");
		var resolver = new MavenExecutionTargetResolver();
		Map<String,MavenProject> reactorModules = new TreeMap<>();
		for (MavenProject module : reactorProjects) {
			ExecutionTarget target = resolver.resolve(root.getBasedir(), module);
			if (reactorModules.putIfAbsent(target.targetId(), module) != null) throw new IllegalStateException("Ambiguous Maven execution target: " + target);
		}
		Map<ExecutionTarget,MavenProject> modules = new TreeMap<>();
		for (ExecutableTestIdentity identity : assignment.tests()) {
			if (identity.target().buildTool() != BuildTool.MAVEN) throw new IllegalStateException("Maven mapping rejects non-Maven execution target: " + identity.target());
			MavenProject module = reactorModules.get(resolver.reactorModuleId(identity.target()));
			if (module == null) throw new IllegalStateException("Assigned Maven execution target is absent from reactor: " + identity.target());
			modules.put(resolver.resolveAssigned(root.getBasedir(), module, identity.target()), module);
		}
		Map<ExecutableTestIdentity,TestCoverage> mapped = new TreeMap<>();
		Map<ExecutableTestIdentity,ExecutableUnmappedTest> unmapped = new TreeMap<>();
		Map<String,SetupScope> scopes = new TreeMap<>();
		Set<ExecutableTestIdentity> evidenceOwners = new TreeSet<>(), executed = new TreeSet<>(), nonExecuted = new TreeSet<>();
		var codec = new ExecutableCoverageFragmentCodec();
		var qualifier = new ExecutableCoverageFragmentQualifier();
		Set<ExecutionTarget> assignedTargets = new TreeSet<>(); assignment.tests().forEach(i -> assignedTargets.add(i.target()));
		Set<Path> inputPaths = new HashSet<>();
		for (ExecutionTarget target : assignedTargets) {
			MavenProject module = modules.get(target);
			Path directory = Path.of(module.getBuild().getDirectory()).resolve("stp");
			String suffix = MavenExecutionTargetResolver.outputSuffix(target);
			Path fragmentFile = directory.resolve("coverage-fragment-v3" + suffix + ".json");
			Path evidenceFile = directory.resolve("execution-evidence-v2" + suffix + ".json");
			if (!inputPaths.add(fragmentFile.toAbsolutePath().normalize()))
				throw new IllegalStateException("Execution targets resolve to the same fragment path: " + target);
			if (!Files.isRegularFile(fragmentFile)) throw new IllegalStateException("Missing module coverage fragment for " + target);
			if (!Files.isRegularFile(evidenceFile)) throw new IllegalStateException("Missing module execution evidence for " + target);
			ExecutableCoverageFragment fragment = codec.deserialize(Files.readAllBytes(fragmentFile));
			binding(fragment.revision().value(), fragment.shardId().value(), target.toString());
			if (!fragment.collectionCompleted()) throw new IllegalStateException("Incomplete module coverage fragment for " + target);
			qualifier.requireTarget(fragment, target);
			if (!ExecutableCoverageMapValidator.validate(fragment).isValid()) throw new IllegalStateException("Invalid module executable fragment for " + target);
			for (var entry : fragment.tests().entrySet()) {
				requireAssigned(entry.getKey(), assignment.tests());
				if (mapped.containsKey(entry.getKey()) || unmapped.containsKey(entry.getKey())) {
					duplicate(entry.getKey());
				}
				mapped.put(entry.getKey(), entry.getValue());
			}
			for (var entry : fragment.unmapped()) {
				requireAssigned(entry.test(), assignment.tests());
				if (mapped.containsKey(entry.test()) || unmapped.containsKey(entry.test())) {
					duplicate(entry.test());
				}
				unmapped.put(entry.test(), entry);
			}
			for (SetupScope scope : fragment.setupScopes()) {
				String key = scope.owner() + "::" + scope.id();
				SetupScope old = scopes.putIfAbsent(key, scope);
				if (old != null && !old.equals(scope)) {
					throw new IllegalStateException("Incompatible duplicate setup scope: " + key);
				}
			}
			MavenMappingEvidence evidence = readEvidenceV2(evidenceFile, target);
			for (ExecutableTestIdentity identity : unionExecutable(evidence.executed(), evidence.nonExecuted())) {
				requireAssigned(identity, assignment.tests());
				if (!evidenceOwners.add(identity)) {
					throw new IllegalStateException("Duplicate execution evidence identity: " + identity);
				}
			}
			executed.addAll(evidence.executed()); nonExecuted.addAll(evidence.nonExecuted());
		}
		ExecutableCoverageFragment result = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION,
				new CoverageMapRevision(revision), new ShardId(shardId), mapped, new ArrayList<>(unmapped.values()), new ArrayList<>(scopes.values()), true);
		Set<ExecutableTestIdentity> owners = MavenMappingEvidence.coverageOwners(result);
		ExecutableFragmentAssignmentValidator.validate(result, assignment, nonExecuted);
		if (!evidenceOwners.equals(assignment.tests())) throw new IllegalStateException("Module evidence does not own exactly the executable shard assignment");
		if (!executed.equals(owners)) {
			Set<ExecutableTestIdentity> missingCoverage = new TreeSet<>(executed); missingCoverage.removeAll(owners);
			Set<ExecutableTestIdentity> coverageWithoutExecution = new TreeSet<>(owners); coverageWithoutExecution.removeAll(executed);
			throw new IllegalStateException("EXECUTED evidence and coverage owners differ; missingCoverage="
					+ missingCoverage + ", coverageWithoutExecution=" + coverageWithoutExecution);
		}
		publishPair(codec.serialize(result), encodeEvidenceV2(executed, nonExecuted));
	}

	private MavenMappingEvidence readEvidenceV2(Path file, ExecutionTarget expected) throws IOException {
		var evidence = MavenMappingEvidence.read(file);
		binding(evidence.revision(), evidence.shardId(), expected.toString());
		if (!expected.equals(evidence.target())) throw new IllegalStateException("Execution target mismatch for evidence: expected " + expected + " but was " + evidence.target());
		return evidence;
	}

	private byte[] encodeEvidenceV2(Set<ExecutableTestIdentity> executed, Set<ExecutableTestIdentity> nonExecuted) {
		JsonObject root = new JsonObject(); root.addProperty("version", 2); root.addProperty("revision", revision); root.addProperty("shardId", shardId);
		root.addProperty("testTarget", testTarget); root.addProperty("buildTool", "maven");
		JsonArray x = new JsonArray(); executed.forEach(id -> x.add(id.toString())); root.add("EXECUTED", x);
		JsonArray n = new JsonArray(); nonExecuted.forEach(id -> n.add(id.toString())); root.add("NON_EXECUTED", n);
		return (new GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n").getBytes(StandardCharsets.UTF_8);
	}

	private void publishPair(byte[] fragment, byte[] evidence) throws Exception {
		Path finalFragment = fragmentOutput.toPath().toAbsolutePath(), finalEvidence = evidenceOutput.toPath().toAbsolutePath();
		Path fragmentParent = finalFragment.getParent(), evidenceParent = finalEvidence.getParent();
		if (fragmentParent != null) Files.createDirectories(fragmentParent);
		if (evidenceParent != null) Files.createDirectories(evidenceParent);
		Path fragmentTemp = finalFragment.resolveSibling("." + finalFragment.getFileName() + ".tmp");
		Path evidenceTemp = finalEvidence.resolveSibling("." + finalEvidence.getFileName() + ".tmp");
		try {
			Files.deleteIfExists(fragmentTemp); Files.deleteIfExists(evidenceTemp);
			Files.write(fragmentTemp, fragment); Files.write(evidenceTemp, evidence);
			move(fragmentTemp, finalFragment); move(evidenceTemp, finalEvidence);
		} catch (IOException failure) {
			Files.deleteIfExists(fragmentTemp); Files.deleteIfExists(evidenceTemp); invalidateFinals(); throw failure;
		}
	}

	private static void move(Path source, Path target) throws IOException {
		try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
		catch (AtomicMoveNotSupportedException unsupported) { Files.move(source, target, StandardCopyOption.REPLACE_EXISTING); }
	}

	private void validateParameters() throws MojoExecutionException {
		if (revision == null || revision.isBlank()) throw new MojoExecutionException("smartTestPicker.revision must not be blank");
		if (shardId == null || shardId.isBlank()) throw new MojoExecutionException("smartTestPicker.shardId must not be blank");
		if (testTarget == null || testTarget.isBlank()) testTarget = "test";
		if (fragmentOutput == null || evidenceOutput == null) throw new MojoExecutionException("Final fragment and evidence outputs are required");
		if (fragmentOutput.toPath().toAbsolutePath().equals(evidenceOutput.toPath().toAbsolutePath())) throw new MojoExecutionException("Final outputs must be distinct");
		if (shardAssignments == null || !shardAssignments.isFile()) throw new MojoExecutionException("STP_MAPPING_TESTS_FILE is required and must exist");
	}

	private void binding(String actualRevision, String actualShard, String owner) {
		if (!revision.equals(actualRevision)) throw new IllegalStateException("Revision mismatch for " + owner);
		if (!shardId.equals(actualShard)) throw new IllegalStateException("Shard mismatch for " + owner);
	}
	private void invalidateFinals() throws MojoExecutionException {
		try {
			if (fragmentOutput != null) {
				Files.deleteIfExists(fragmentOutput.toPath());
			}
			if (evidenceOutput != null) {
				Files.deleteIfExists(evidenceOutput.toPath());
			}
		}
		catch (IOException failure) {
			throw new MojoExecutionException("Failed to invalidate final shard outputs", failure);
		}
	}
	private static void duplicate(ExecutableTestIdentity identity) { throw new IllegalStateException("Duplicate module fragment identity: " + identity); }
	private static void requireAssigned(ExecutableTestIdentity identity, Set<ExecutableTestIdentity> assigned) { if (!assigned.contains(identity)) throw new IllegalStateException("Unexpected executable identity outside shard assignment: " + identity); }
	private static Set<ExecutableTestIdentity> unionExecutable(Set<ExecutableTestIdentity> a, Set<ExecutableTestIdentity> b) { Set<ExecutableTestIdentity> result = new TreeSet<>(a); result.addAll(b); return result; }
}
