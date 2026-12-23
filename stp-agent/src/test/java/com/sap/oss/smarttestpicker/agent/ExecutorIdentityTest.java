// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.coverage.ExecutableCoverageFragmentJoiner;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import example.fixture.ExecutorIdentityFixtureMain;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorIdentityTest {
	@TempDir Path directory;
	static Stream<Arguments> scenarios() {
		return Stream.of("factory-runnable", "factory-callable", "remove", "retain", "reuse", "reverse", "equal",
				"completion", "rejection", "cancel").flatMap(s -> Stream.of(Arguments.of(s, false), Arguments.of(s, true)));
	}

	@ParameterizedTest(name = "{0} agent={1}")
	@MethodSource("scenarios")
	void preservesReferencesAndCoverage(String scenario, boolean agent) throws Exception {
		Path jar = Path.of(System.getProperty("stp.agent.jar"));
		Path original = Path.of(ExecutorIdentityFixtureMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		Path classes = directory.resolve("fixture-classes");
		try (var paths = Files.walk(original.resolve("example"))) {
			for (Path source : paths.toList()) {
				Path target = classes.resolve(original.relativize(source));
				if (Files.isDirectory(source)) Files.createDirectories(target); else Files.copy(source, target);
			}
		}
		Path fragment = directory.resolve("fragment.json"), log = directory.resolve("process.log");
		Path sources = directory.resolve("sources.txt"); Files.writeString(sources, classes + "\n");
		var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-Xverify:all"));
		if (agent) command.add("-javaagent:" + jar + "=output=" + directory.resolve("diagnostic.json")
				+ ";fragmentOutput=" + fragment + ";schemaVersion=3;executionTarget=gradle::test;revision=fixture"
				+ ";shardId=identity;runId=identity-run;includes=example.instrumented.;productionSourcesFile=" + sources + ";requireInstrumentation=true");
		command.addAll(List.of("-cp", classes + java.io.File.pathSeparator + jar,
				ExecutorIdentityFixtureMain.class.getName(), scenario));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(process.waitFor(40, TimeUnit.SECONDS), "bounded fixture process");
			assertEquals(0, process.exitValue(), Files.readString(log));
		} finally { if (process.isAlive()) { process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS); } }
		assertTrue(Files.readString(log).contains("identity-fixture-ok"));
		if (!agent) return;
		var decoded = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragment));
		Set<ExecutableTestIdentity> owners = scenario.startsWith("factory") || scenario.equals("rejection")
				? Set.of(identity("first")) : Set.of(identity("first"), identity("second"));
		if (scenario.equals("reverse") && !decoded.collectionCompleted()) {
			// Ambiguous ownership is allowed only if it cannot produce an accepted map.
			var inventory = new ExecutableTestInventory(decoded.revision(), owners);
			var plan = new ExecutableShardPlan(decoded.revision(), Map.of(decoded.shardId(), owners));
			assertThrows(IllegalArgumentException.class, () -> new ExecutableCoverageFragmentJoiner().join(
					inventory, plan, List.of(decoded), Set.of(), Instant.EPOCH, new GeneratorProvenance("test", "test", null, "17")));
			return;
		}
		assertTrue(decoded.collectionCompleted(), Files.readString(fragment));
		assertTrue(decoded.unmapped().isEmpty(), decoded.unmapped().toString());
		assertEquals(owners, decoded.tests().keySet());
		for (var owner : owners) {
			Set<MethodIdentity> expected = new HashSet<>();
			expected.add(method("direct"));
			if (Set.of("retain", "reverse", "equal", "completion").contains(scenario)
					|| scenario.equals("reuse") && owner.test().methodName().equals("second"))
				expected.add(method(owner.test().methodName()));
			var coverage = decoded.tests().get(owner);
			assertEquals(TestOutcome.PASS, coverage.outcome());
			assertEquals(CollectionStatus.COLLECTED_WITH_COVERAGE, coverage.collectionStatus());
			assertEquals(expected, coverage.coveredMethods(), owner + " must retain exact direct and worker coverage");
		}
	}
	private static ExecutableTestIdentity identity(String owner) {
		return ExecutableTestIdentity.parse("gradle::test::fixture.ExecutorIdentityTests#" + owner);
	}
	private static MethodIdentity method(String name) {
		return new MethodIdentity("example.instrumented.ExecutorIdentityWork", name, "()I");
	}
}
