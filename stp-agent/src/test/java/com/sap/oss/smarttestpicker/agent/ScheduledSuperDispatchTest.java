// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.MethodIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import example.fixture.ScheduledSuperFixtureMain;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledSuperDispatchTest {
	@TempDir Path directory;

	static Stream<Arguments> schedulingCases() {
		var cases = new ArrayList<Arguments>();
		for (String path : List.of("override", "direct", "virtual", "interface")) {
			for (String shape : List.of("runnable", "callable", "rate", "delay")) {
				for (boolean agent : new boolean[] {false, true}) {
					cases.add(Arguments.of(path, shape, false, agent));
					if (path.equals("override") || path.equals("direct"))
						cases.add(Arguments.of(path, shape, true, agent));
				}
			}
		}
		return cases.stream();
	}

	@ParameterizedTest(name = "{0} {1} throwing={2} agent={3}")
	@MethodSource("schedulingCases")
	void preservesDispatchAndWorkerCoverage(String path, String shape, boolean throwing, boolean agent) throws Exception {
		Path agentJar = Path.of(System.getProperty("stp.agent.jar"));
		Path classes = directory.resolve("fixture-classes");
		Path original = Path.of(ScheduledSuperFixtureMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		try (var paths = Files.walk(original.resolve("example"))) {
			for (Path source : paths.toList()) {
				Path target = classes.resolve(original.relativize(source));
				if (Files.isDirectory(source)) Files.createDirectories(target);
				else Files.copy(source, target);
			}
		}
		Path fragment = directory.resolve("fragment.json");
		Path diagnostic = directory.resolve("agent-diagnostic.json");
		Path sources = directory.resolve("sources.txt");
		Files.writeString(sources, classes + "\n");
		var command = new ArrayList<String>();
		command.add(Path.of(System.getProperty("java.home"), "bin/java").toString());
		command.add("-Xverify:all");
		if (agent) command.add("-javaagent:" + agentJar + "=output=" + diagnostic + ";fragmentOutput=" + fragment
				+ ";schemaVersion=3;executionTarget=gradle::test;revision=fixture-revision;shardId=scheduled"
				+ ";runId=scheduled-run;includes=example.instrumented.;productionSourcesFile=" + sources
				+ ";requireInstrumentation=true");
		command.addAll(List.of("-cp", classes + java.io.File.pathSeparator + agentJar,
				ScheduledSuperFixtureMain.class.getName(), path, shape, Boolean.toString(throwing)));
		Path log = directory.resolve("process.log");
		Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(process.waitFor(40, TimeUnit.SECONDS), "bounded fixture process: " + command);
			assertEquals(0, process.exitValue(), Files.readString(log));
		} finally {
			if (process.isAlive()) { process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS); }
		}
		assertTrue(Files.readString(log).contains("scheduled-super-ok"), Files.readString(log));
		if (!agent) return;
		var decoded = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragment));
		assertTrue(decoded.collectionCompleted(), Files.readString(diagnostic));
		assertTrue(decoded.unmapped().isEmpty(), decoded.unmapped().toString());
		assertEquals(Set.of(identity("first"), identity("second")), decoded.tests().keySet());
		for (String owner : List.of("first", "second")) {
			var coverage = decoded.tests().get(identity(owner));
			assertEquals(TestOutcome.PASS, coverage.outcome());
			assertEquals(CollectionStatus.COLLECTED_WITH_COVERAGE, coverage.collectionStatus());
			assertEquals(Set.of("example.instrumented.ScheduledWorker"), coverage.coveredClasses());
			assertEquals(Set.of(new MethodIdentity("example.instrumented.ScheduledWorker", owner, "()I")),
					coverage.coveredMethods(), "worker coverage must remain exclusive to " + owner);
		}
	}

	private static ExecutableTestIdentity identity(String method) {
		return ExecutableTestIdentity.parse("gradle::test::fixture.ScheduledSuperTests#" + method);
	}
}
