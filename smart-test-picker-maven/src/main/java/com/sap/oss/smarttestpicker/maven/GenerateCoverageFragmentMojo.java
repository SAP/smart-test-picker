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
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.CoverageFragment;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.ShardId;
import com.sap.oss.smarttestpicker.coverage.model.SetupScope;
import com.sap.oss.smarttestpicker.coverage.model.SetupScopeType;
import com.sap.oss.smarttestpicker.coverage.model.TestContainer;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedReason;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedTest;
import com.sap.oss.smarttestpicker.coverage.serialization.CoverageFragmentCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.model.BuildTool;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.ExecutableCoverageFragmentQualifier;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableShardAssignmentCodec;
import com.sap.oss.smarttestpicker.coverage.validation.CoverageMapValidator;
import com.sap.oss.smarttestpicker.mapper.CoverageMapperJaxb;

/** Generates JaCoCo fragments or validates and finalizes schema-v3 ASM fragments with assignment absorption. */
@Mojo(name = "generate-coverage-fragment", defaultPhase = LifecyclePhase.VERIFY)
public class GenerateCoverageFragmentMojo extends AbstractMojo
{
	/** Choose ASM or JACOCO for explicitly activated collection. Default: {@code ASM} for schema 3, {@code JACOCO} for legacy schemas. */
	@Parameter(property = "smartTestPicker.coverageCollector")
	private String coverageCollector;
	/** Directory containing per-test JaCoCo session execution data. Default: {@code ${project.build.directory}/jacoco}. */
	@Parameter(defaultValue = "${project.build.directory}/jacoco", required = true)
	private File execDir;

	/** Directory of JaCoCo XML coverage reports consumed by this goal. Default: {@code ${project.build.directory}/jacoco-xml}. */
	@Parameter(defaultValue = "${project.build.directory}/jacoco-xml", required = true)
	private File reportsDir;

	/** Surefire XML outcome reports used when finalizing collected coverage. Default: {@code ${project.build.directory}/surefire-reports}. */
	@Parameter(defaultValue = "${project.build.directory}/surefire-reports")
	private File surefireReportsDir;

	/** Failsafe XML outcome reports used when finalizing collected coverage. Default: {@code ${project.build.directory}/failsafe-reports}. */
	@Parameter(defaultValue = "${project.build.directory}/failsafe-reports")
	private File failsafeReportsDir;

	/** Revision-bound executable shard assignment; preparation may only narrow each target's effective selection. Default: {@code ${env.STP_MAPPING_TESTS_FILE}}. */
	@Parameter(defaultValue = "${env.STP_MAPPING_TESTS_FILE}", property = "smartTestPicker.testsFile")
	private File assignmentFile;

	/** Exact source revision to which the assignment and fragment must be bound. Default: {@code unset; required for mapping}. */
	@Parameter(property = "smartTestPicker.revision", required = true)
	private String revision;

	/** Shard identifier that must match the assignment and all collected fragments. Default: {@code unset; required for mapping}. */
	@Parameter(property = "smartTestPicker.shardId", required = true)
	private String shardId;

	/** Select the logical schema 2 or executable schema 3 path supported by this goal. Default: {@code 2}. */
	@Parameter(defaultValue = "2", property = "smartTestPicker.schemaVersion", required = true)
	private int schemaVersion = CoverageMapContract.SCHEMA_VERSION;

	/** Canonical build execution target that owns the fragment's test identities. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.executionTarget")
	private String executionTarget;

	/** Accepted coverage fragment output path; not a published coverage map. Default: {@code ${project.build.directory}/coverage-fragment-v2.json}. */
	@Parameter(defaultValue = "${project.build.directory}/coverage-fragment-v2.json",
			property = "smartTestPicker.fragmentOutput", required = true)
	private File fragmentOutput;

	/** Execution-evidence output path, separate from the coverage fragment. Default: {@code ${project.build.directory}/execution-evidence-v1.json}. */
	@Parameter(defaultValue = "${project.build.directory}/execution-evidence-v1.json",
			property = "smartTestPicker.evidenceOutput", required = true)
	private File evidenceOutput;

	/** Prepared coverage fragment path for one module/target. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.moduleFragmentOutput")
	private File moduleFragmentOutput;

	/** Prepared execution-evidence path for one module/target. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.moduleEvidenceOutput")
	private File moduleEvidenceOutput;
	/** Prepared ASM agent diagnostic path for one module/target. Default: {@code unset}. */
	@Parameter(property = "smartTestPicker.moduleDiagnosticOutput")
	private File moduleDiagnosticOutput;

	/** Legacy test-target label or execution target supplied by orchestration. Default: {@code test}. */
	@Parameter(defaultValue = "test", property = "smartTestPicker.testTarget")
	private String testTarget;

	@Override
	public void execute() throws MojoExecutionException
	{
		if (revision == null || revision.isBlank()) throw new MojoExecutionException("smartTestPicker.revision must not be blank");
		if (shardId == null || shardId.isBlank()) throw new MojoExecutionException("smartTestPicker.shardId must not be blank");
		ExecutionTarget target = validateRuntimeContext();
		selectOutputs();
		if (MavenCoverageCollectorBackend.selected(MavenCollectorDefaults.resolve(coverageCollector, schemaVersion))
				== MavenCoverageCollectorBackend.ASM) {
			finalizeAsm(target);
			return;
		}
		if (evidenceOutput == null) evidenceOutput = new File(fragmentOutput.getAbsoluteFile().getParentFile(), "execution-evidence-v1.json");
		if (testTarget == null || testTarget.isBlank()) testTarget = "test";
		try { Files.deleteIfExists(fragmentOutput.toPath()); }
		catch (IOException failure) { throw new MojoExecutionException("Failed to invalidate previous coverage fragment", failure); }
		try { Files.deleteIfExists(evidenceOutput.toPath()); }
		catch (IOException failure) { throw new MojoExecutionException("Failed to invalidate previous execution evidence", failure); }
		if (schemaVersion == CoverageMapContract.SCHEMA_V3) reconcileSkippedReports(target);

		CoverageFragment fragment = collect(target);
		var validation = CoverageMapValidator.validate(fragment);
		if (!validation.isValid()) throw new MojoExecutionException("Invalid coverage fragment: " + validation.errors().get(0));
		byte[] bytes;
		if (schemaVersion == CoverageMapContract.SCHEMA_VERSION) {
			CoverageFragmentCodec codec = new CoverageFragmentCodec();
			bytes = codec.serialize(fragment);
			codec.deserialize(bytes);
		} else {
			var qualifier = new ExecutableCoverageFragmentQualifier();
			var executable = qualifier.qualify(fragment, target);
			qualifier.requireTarget(executable, target);
			ExecutableCoverageFragmentCodec codec = new ExecutableCoverageFragmentCodec();
			bytes = codec.serialize(executable);
			codec.deserialize(bytes);
		}
		writeAtomically(bytes);
		writeExecutionEvidence(target);
		getLog().info("[SmartTestPicker] Generated schema-v" + schemaVersion + " coverage fragment: " + fragmentOutput
				+ " (" + fragment.tests().size() + " mapped, " + fragment.unmapped().size()
				+ " unmapped, completed=" + fragment.collectionCompleted() + ")");
	}

	private void finalizeAsm(ExecutionTarget target) throws MojoExecutionException {
		try {
			if (schemaVersion != CoverageMapContract.SCHEMA_V3 || moduleFragmentOutput == null || moduleEvidenceOutput == null)
				throw new IllegalArgumentException("ASM finalization requires prepared schema-v3 module outputs");
			if (fragmentOutput.toPath().toAbsolutePath().normalize().equals(evidenceOutput.toPath().toAbsolutePath().normalize()))
				throw new IllegalArgumentException("ASM fragment and evidence outputs must be distinct");
			Files.deleteIfExists(evidenceOutput.toPath());
			if (assignmentFile == null || !assignmentFile.isFile()) throw new IllegalArgumentException("ASM finalization requires the shard assignment");
			var assignment = new ExecutableShardAssignmentCodec().deserialize(Files.readAllBytes(assignmentFile.toPath()));
			if (!revision.equals(assignment.revision().value()) || !shardId.equals(assignment.shardId().value()))
				throw new IllegalArgumentException("ASM assignment revision/shard mismatch");
			Set<ExecutableTestIdentity> assigned = new TreeSet<>();
			assignment.tests().stream().filter(i -> i.target().equals(target)).forEach(assigned::add);
			if (assigned.isEmpty()) {
				if (fragmentOutput.exists()) throw new IllegalArgumentException("Unexpected ASM fragment for unassigned target " + target);
				getLog().info("[SmartTestPicker] No ASM assignment for " + target + "; no fragment/evidence produced");
				return;
			}
			if (moduleDiagnosticOutput == null || !moduleDiagnosticOutput.isFile())
				throw new IllegalArgumentException("Missing ASM agent diagnostic for " + target);
			var diagnostic = com.google.gson.JsonParser.parseString(Files.readString(moduleDiagnosticOutput.toPath())).getAsJsonObject();
			if (!"agent-shell-1".equals(diagnostic.get("schemaVersion").getAsString()))
				throw new IllegalArgumentException("Unsupported ASM agent diagnostic");
			var configuration = diagnostic.getAsJsonObject("configuration");
			if (!revision.equals(configuration.get("revision").getAsString()) || !shardId.equals(configuration.get("shardId").getAsString())
					|| !fragmentOutput.toPath().toAbsolutePath().normalize().equals(Path.of(configuration.get("fragmentOutput").getAsString()).toAbsolutePath().normalize()))
				throw new IllegalArgumentException("ASM diagnostic does not match prepared revision/shard/fragment");
			long instrumented = diagnostic.getAsJsonObject("metrics").get("classesTransformed").getAsLong();
			if (instrumented <= 0) throw new IllegalArgumentException("ASM scope matched zero instrumented classes: classesTransformed="
					+ instrumented + "; includes=" + configuration.get("includes") + "; excludes=" + configuration.get("excludes"));
			if (!fragmentOutput.isFile()) throw new IllegalArgumentException("Missing ASM coverage fragment for " + target);
			byte[] observedBytes = Files.readAllBytes(fragmentOutput.toPath());
			var fragmentCodec = new ExecutableCoverageFragmentCodec();
			var fragment = fragmentCodec.deserialize(observedBytes);
			new ExecutableCoverageFragmentQualifier().requireTarget(fragment, target);
			// Absorption never repairs an incomplete fragment, including ERROR setup diagnostics.
			if (!fragment.collectionCompleted()) throw new IllegalArgumentException("Fragment collection is not completed");
			if (!assignment.revision().equals(fragment.revision()))
				throw new IllegalArgumentException("Fragment revision does not match assignment revision");
			if (!assignment.shardId().equals(fragment.shardId()))
				throw new IllegalArgumentException("Fragment shard does not match assignment shard");
			var observedJson = com.google.gson.JsonParser.parseString(new String(observedBytes, StandardCharsets.UTF_8)).getAsJsonObject();
			var absorption = com.sap.oss.smarttestpicker.coverage.ExecutableAssignmentAbsorption.apply(fragment, assigned, observedJson);
			fragment = absorption.fragment();
			var absorbed = absorption.absorbed();
			Set<ExecutableTestIdentity> nonExecuted = new TreeSet<>();
			for (var entry : fragment.unmapped()) {
				if (entry.reason() == UnmappedReason.SKIPPED) nonExecuted.add(entry.test());
			}
			var local = new com.sap.oss.smarttestpicker.coverage.model.ExecutableShardAssignment(
					assignment.version(), assignment.revision(), assignment.shardId(), assigned);
			com.sap.oss.smarttestpicker.coverage.validation.ExecutableFragmentAssignmentValidator.validate(fragment, local, nonExecuted);
			// Only a complete, exactly accounted fragment may contain identity-local collection failures.
			for (var entry : fragment.unmapped()) {
				if (entry.reason() != UnmappedReason.SKIPPED && entry.reason() != UnmappedReason.FAILED
						&& entry.reason() != UnmappedReason.COLLECTION_FAILED)
					throw new IllegalArgumentException("Unsafe ASM collection outcome: " + entry);
			}
			var evidence = new MavenMappingEvidence(revision, shardId, target,
					MavenMappingEvidence.coverageOwners(fragment), nonExecuted);
			String evidenceJson = absorption.withAudit(evidence.moduleJson());
			if (!absorbed.isEmpty()) {
				absorption.writeIfChanged(fragmentOutput.toPath());
				getLog().warn("[SmartTestPicker] Absorbed " + absorbed.size()
						+ " assigned tests as COLLECTION_FAILED: ASSIGNED_TEST_NOT_REPORTED " + absorbed);
			}
			Path output = evidenceOutput.toPath().toAbsolutePath(); Files.createDirectories(output.getParent());
			Path temporary = Files.createTempFile(output.getParent(), ".asm-evidence-", ".tmp");
			try {
				Files.writeString(temporary, evidenceJson);
				try { Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
				catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING); }
			} finally { Files.deleteIfExists(temporary); }
			getLog().info("[SmartTestPicker] Finalized ASM evidence v2 for " + target + ": " + evidenceOutput);
		} catch (Exception failure) {
			throw new MojoExecutionException("Cannot finalize ASM mapping evidence: " + failure.getMessage(), failure);
		}
	}



	private void reconcileSkippedReports(ExecutionTarget target) throws MojoExecutionException
	{
		if (assignmentFile == null || !assignmentFile.isFile()) return;
		try
		{
			var assignment = new ExecutableShardAssignmentCodec().deserialize(Files.readAllBytes(assignmentFile.toPath()));
			Set<TestIdentity> assigned = new TreeSet<>();
			assignment.tests().stream().filter(test -> test.target().equals(target))
					.forEach(test -> assigned.add(test.test()));
			Set<String> skipped = new HashSet<>();
			readSkippedReports(surefireReportsDir, skipped);
			readSkippedReports(failsafeReportsDir, skipped);
			for (TestIdentity identity : assigned)
			{
				String key = identity.className() + "#" + identity.methodName();
				if (!skipped.contains(key)) continue;
				String fileName = "session_report-skipped-" + Integer.toHexString(identity.toString().hashCode()) + ".non-executed";
				Path file = execDir.toPath().resolve(fileName);
				Files.createDirectories(file.getParent());
				Files.writeString(file, "format=1\nclassName=" + identity.className() + "\nmethodName="
						+ identity.methodName() + "\nmethodParameterTypes=" + identity.methodParameterTypes() + "\n");
			}
		}
		catch (Exception failure)
		{
			throw new MojoExecutionException("Failed to reconcile authoritative Maven skipped-test reports", failure);
		}
	}

	private static void readSkippedReports(File directory, Set<String> skipped) throws Exception
	{
		if (directory == null || !directory.isDirectory()) return;
		File[] reports = directory.listFiles((dir, name) -> name.startsWith("TEST-") && name.endsWith(".xml"));
		if (reports == null) return;
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
		factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
		factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
		factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
		for (File report : reports)
		{
			var cases = factory.newDocumentBuilder().parse(report).getElementsByTagName("testcase");
			for (int index = 0; index < cases.getLength(); index++)
			{
				var testCase = (org.w3c.dom.Element) cases.item(index);
				if (testCase.getElementsByTagName("skipped").getLength() == 0) continue;
				String method = testCase.getAttribute("name").replaceFirst("[\\[(].*$", "");
				skipped.add(testCase.getAttribute("classname") + "#" + method);
			}
		}
	}

	private ExecutionTarget validateRuntimeContext() throws MojoExecutionException {
		if (schemaVersion != CoverageMapContract.SCHEMA_VERSION && schemaVersion != CoverageMapContract.SCHEMA_V3)
			throw new MojoExecutionException("Unsupported runtime schema version: " + schemaVersion);
		if (schemaVersion == CoverageMapContract.SCHEMA_VERSION) {
			if (executionTarget != null)
				throw new MojoExecutionException("Schema-v2 mapping does not accept an execution target");
			return null;
		}
		if (executionTarget == null || executionTarget.isBlank())
			throw new MojoExecutionException("Schema-v3 mapping requires an execution target");
		try {
			ExecutionTarget parsed = ExecutionTarget.parse(executionTarget);
			if (parsed.buildTool() != BuildTool.MAVEN)
				throw new IllegalArgumentException("Maven mapping requires a Maven execution target");
			return parsed;
		}
		catch (IllegalArgumentException failure) {
			throw new MojoExecutionException("Malformed execution target: " + executionTarget, failure);
		}
	}

	private void selectOutputs() throws MojoExecutionException
	{
		boolean moduleFragmentConfigured = moduleFragmentOutput != null;
		boolean moduleEvidenceConfigured = moduleEvidenceOutput != null;
		if (moduleFragmentConfigured != moduleEvidenceConfigured)
			throw new MojoExecutionException("smartTestPicker.moduleFragmentOutput and smartTestPicker.moduleEvidenceOutput must be supplied together");
		if (moduleFragmentConfigured)
		{
			fragmentOutput = moduleFragmentOutput;
			evidenceOutput = moduleEvidenceOutput;
		}
	}

	private void writeExecutionEvidence(ExecutionTarget target) throws MojoExecutionException
	{
		try
		{
			Set<TestIdentity> executed = new TreeSet<>(), nonExecuted = new TreeSet<>();
			File[] identities = execDir.listFiles((dir, name) -> name.startsWith("session_") && name.endsWith(".identity"));
			File[] skipped = execDir.listFiles((dir, name) -> name.startsWith("session_") && name.endsWith(".non-executed"));
			if (identities != null) for (File file : identities) executed.add(readTestIdentity(file));
			if (skipped != null) for (File file : skipped) nonExecuted.add(readTestIdentity(file));
			nonExecuted.removeAll(executed);
			JsonObject root = new JsonObject(); root.addProperty("version", schemaVersion == 3 ? 2 : 1); root.addProperty("revision", revision);
			root.addProperty("shardId", shardId);
			if (schemaVersion == 2) {
				root.addProperty("testTarget", testTarget);
				root.addProperty("buildTool", "maven");
			} else {
				root.addProperty("executionTarget", target.toString());
			}
			JsonArray x = new JsonArray(); executed.forEach(id -> x.add(schemaVersion == 3
					? new ExecutableTestIdentity(target, id).toString() : id.toString())); root.add("EXECUTED", x);
			JsonArray n = new JsonArray(); nonExecuted.forEach(id -> n.add(schemaVersion == 3
					? new ExecutableTestIdentity(target, id).toString() : id.toString())); root.add("NON_EXECUTED", n);
			File parent = evidenceOutput.getAbsoluteFile().getParentFile(); if (parent != null) Files.createDirectories(parent.toPath());
			Files.writeString(evidenceOutput.toPath(), new GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n");
		}
		catch (Exception failure) { throw new MojoExecutionException("Failed to write exact execution evidence", failure); }
	}

	private static TestIdentity readTestIdentity(File file) throws IOException
	{
		Map<String,String> values = readIdentity(file);
		return new TestIdentity(required(values,"className"),required(values,"methodName"),values.getOrDefault("methodParameterTypes",""));
	}

	private CoverageFragment collect(ExecutionTarget target) throws MojoExecutionException
	{
		Map<TestIdentity, TestCoverage> tests = new HashMap<>();
		Map<TestIdentity, UnmappedTest> unmapped = new HashMap<>();
		Set<TestIdentity> seen = new HashSet<>();
		Set<TestIdentity> observed = new HashSet<>();
		boolean completed = execDir.isDirectory() && reportsDir.isDirectory();
		File[] identities = execDir.listFiles((dir, name) -> name.startsWith("session_") && name.endsWith(".identity"));
		File[] execFiles = execDir.listFiles((dir, name) -> name.startsWith("session_")
				&& !name.startsWith("session_setup_") && name.endsWith(".exec"));
		if (identities == null) identities = new File[0];
		if (execFiles == null) execFiles = new File[0];
		Set<String> identityBases = new HashSet<>();
		CoverageMapperJaxb mapper = new CoverageMapperJaxb(reportsDir);
		List<SetupScope> setupScopes = new ArrayList<>();

		for (File identityFile : identities)
		{
			String base = stripSuffix(identityFile.getName(), ".identity");
			identityBases.add(base);
			TestIdentity identity;
			TestOutcome outcome;
			try
			{
				Map<String, String> values = readIdentity(identityFile);
				identity = new TestIdentity(required(values, "className"), required(values, "methodName"),
						values.getOrDefault("methodParameterTypes", ""));
				observed.add(identity);
				outcome = TestOutcome.valueOf(required(values, "outcome"));
			}
			catch (Exception malformed)
			{
				completed = false;
				getLog().warn("[SmartTestPicker] Invalid identity artifact " + identityFile + ": " + malformed.getMessage());
				continue;
			}

			if (outcome == TestOutcome.FAIL)
			{
				seen.add(identity);
				tests.remove(identity);
				unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.FAILED));
				continue;
			}

			if (!seen.add(identity))
			{
				if (unmapped.containsKey(identity) && unmapped.get(identity).reason() == UnmappedReason.FAILED)
					continue;
				completed = false;
				tests.remove(identity);
				unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.COLLECTION_FAILED));
				continue;
			}

			File exec = new File(execDir, base + ".exec");
			File status = new File(reportsDir, base + ".status");
			if (!exec.isFile() || !status.isFile())
			{
				completed = false;
				unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.COLLECTION_FAILED));
				continue;
			}

			try
			{
				String reportStatus = Files.readString(status.toPath(), StandardCharsets.UTF_8).trim();
				if ("EMPTY".equals(reportStatus))
				{
					tests.put(identity, new TestCoverage(Set.of(), Set.of(), outcome, CollectionStatus.COLLECTED_EMPTY));
				}
				else if ("COVERED".equals(reportStatus))
				{
					var coverage = mapper.readSchemaV2Coverage(new File(reportsDir, base + ".xml"));
					CollectionStatus collectionStatus = coverage.coveredClasses().isEmpty()
							? CollectionStatus.COLLECTED_EMPTY : CollectionStatus.COLLECTED_WITH_COVERAGE;
					tests.put(identity, new TestCoverage(coverage.coveredClasses(), coverage.coveredMethods(), outcome, collectionStatus));
				}
				else
				{
					completed = false;
					unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.COLLECTION_FAILED));
				}
			}
			catch (Exception unsafe)
			{
				completed = false;
				unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.COLLECTION_FAILED));
				getLog().warn("[SmartTestPicker] Unsafe coverage artifact for " + identity + ": " + unsafe.getMessage());
			}
		}

		for (File exec : execFiles)
			if (!identityBases.contains(stripSuffix(exec.getName(), ".exec"))) completed = false;
		File[] nonExecuted = execDir.listFiles((dir, name) -> name.startsWith("session_") && name.endsWith(".non-executed"));
		if (schemaVersion == CoverageMapContract.SCHEMA_V3 && nonExecuted != null)
			addSkippedAssignedIdentities(target, nonExecuted, observed, unmapped);
		if (identities.length == 0 && execFiles.length == 0 && (nonExecuted == null || nonExecuted.length == 0)) completed = false;
		File[] setup = execDir.listFiles((dir, name) -> name.startsWith("session_setup_") && name.endsWith(".setup"));
		if (setup != null) for (File setupFile : setup)
		{
			String base = stripSuffix(setupFile.getName(), ".setup");
			try
			{
				String container = required(readIdentity(setupFile), "container");
				File status = new File(reportsDir, base + ".status");
				if (!status.isFile()) throw new IllegalArgumentException("missing setup report status");
				String state = Files.readString(status.toPath(), StandardCharsets.UTF_8).trim();
				Set<String> classes = Set.of();
				if ("COVERED".equals(state)) classes = mapper.readSchemaV2Coverage(
						new File(reportsDir, base + ".xml")).coveredClasses();
				else if (!"EMPTY".equals(state)) throw new IllegalArgumentException("unsafe setup report status " + state);
				if (!classes.isEmpty()) setupScopes.add(new SetupScope("junit-container:" + container,
						SetupScopeType.FRAMEWORK_SETUP, classes, Set.of(new TestContainer(container))));
			}
			catch (Exception unsafe)
			{
				completed = false;
				getLog().warn("[SmartTestPicker] Unsafe setup coverage artifact " + setupFile + ": " + unsafe.getMessage());
			}
		}

		return new CoverageFragment(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision(revision),
				new ShardId(shardId), tests, new ArrayList<>(unmapped.values()), setupScopes, completed);
	}

	private void addSkippedAssignedIdentities(ExecutionTarget target, File[] nonExecuted,
			Set<TestIdentity> observed, Map<TestIdentity, UnmappedTest> unmapped) throws MojoExecutionException
	{
		if (assignmentFile == null || !assignmentFile.isFile()) return;
		try
		{
			var assignment = new ExecutableShardAssignmentCodec().deserialize(Files.readAllBytes(assignmentFile.toPath()));
			Set<TestIdentity> assigned = new HashSet<>();
			assignment.tests().stream().filter(test -> test.target().equals(target))
					.forEach(test -> assigned.add(test.test()));
			for (File file : nonExecuted)
			{
				TestIdentity identity = readTestIdentity(file);
				// Any execution observation wins, just as it does in EXECUTED/NON_EXECUTED evidence.
				if (assigned.contains(identity) && !observed.contains(identity))
					unmapped.put(identity, new UnmappedTest(identity, UnmappedReason.SKIPPED));
			}
		}
		catch (Exception failure)
		{
			throw new MojoExecutionException("Failed to account for assigned non-executed tests", failure);
		}
	}

	private static Map<String, String> readIdentity(File file) throws IOException
	{
		Map<String, String> values = new HashMap<>();
		for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8))
		{
			int separator = line.indexOf('=');
			if (separator <= 0 || values.put(line.substring(0, separator), line.substring(separator + 1)) != null)
				throw new IllegalArgumentException("malformed or duplicate field");
		}
		if (!"1".equals(values.get("format"))) throw new IllegalArgumentException("unsupported identity format");
		return values;
	}

	private static String required(Map<String, String> values, String name)
	{
		String value = values.get(name);
		if (value == null || value.isBlank()) throw new IllegalArgumentException("missing " + name);
		return value;
	}

	private void writeAtomically(byte[] bytes) throws MojoExecutionException
	{
		try
		{
			File parent = fragmentOutput.getAbsoluteFile().getParentFile();
			if (parent != null) Files.createDirectories(parent.toPath());
			File temporary = new File(parent, fragmentOutput.getName() + ".tmp");
			Files.deleteIfExists(temporary.toPath());
			Files.write(temporary.toPath(), bytes);
			try { Files.move(temporary.toPath(), fragmentOutput.toPath(), StandardCopyOption.ATOMIC_MOVE); }
			catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary.toPath(), fragmentOutput.toPath()); }
		}
		catch (IOException failure)
		{
			throw new MojoExecutionException("Failed to write schema-v" + schemaVersion + " coverage fragment", failure);
		}
	}

	private static String stripSuffix(String value, String suffix)
	{
		return value.substring(0, value.length() - suffix.length());
	}
}
