// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.coverage.model.ExecutableShardAssignment;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.MethodIdentity;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableShardAssignmentCodec;
import example.fixture.QueueOccurrenceFixtureMain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The submitting owner travels with the JDK queue occurrence, never with the task reference. */
class QueueOccurrenceContextTest {
	private static final String WORK = "example.instrumented.QueueOccurrenceWork";
	private static final String FLAG = "-Dstp.executor.queueOccurrence=true";

	@TempDir
	Path temporary;

	record Expect(Map<String, Set<String>> owners, Map<String, Integer> workerCounts, boolean wrapped,
			boolean complete, List<String> properties) {
	}

	static Expect exact(Map<String, Set<String>> owners, Map<String, Integer> counts) {
		return new Expect(owners, counts, false, true, List.of());
	}

	static Map<String, Set<String>> owners(Object... pairs) {
		if (pairs.length % 2 != 0) throw new IllegalArgumentException("owner/method pairs expected: " + pairs.length);
		Map<String, Set<String>> result = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], Set.of(((String) pairs[i + 1]).split(",")));
		return result;
	}

	static final Map<String, Set<String>> A_WORKER_B_DIRECT = owners("A", "directA,worker", "B", "directB");
	static final Map<String, Set<String>> BOTH_WORKER = owners("A", "directA,worker", "B", "directB,worker");
	static final Map<String, Set<String>> B_WORKER_ONLY = owners("A", "directA", "B", "directB,worker");
	static final Map<String, Integer> ONE_EACH = Map.of("A", 1, "B", 1);

	static final Map<String, Expect> CASES = new LinkedHashMap<>();
	static {
		CASES.put("reject-before", exact(A_WORKER_B_DIRECT, Map.of("A", 1)));
		CASES.put("reject-during", exact(A_WORKER_B_DIRECT, Map.of("A", 1)));
		CASES.put("reject-after", exact(A_WORKER_B_DIRECT, Map.of("A", 1)));
		CASES.put("same-accepted", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("later-first", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("replace-after", exact(B_WORKER_ONLY, Map.of("B", 1)));
		CASES.put("replace-handler", exact(B_WORKER_ONLY, Map.of("B", 1)));
		CASES.put("remove-first-abq", exact(B_WORKER_ONLY, Map.of("B", 1)));
		CASES.put("remove-first-lbq", exact(B_WORKER_ONLY, Map.of("B", 1)));
		CASES.put("interior-remove-abq", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("interior-remove-lbq", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("bulk-remove-abq", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("bulk-remove-lbq", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("submit", exact(owners("A", "directA,worker,call", "B", "directB,worker,fail"), ONE_EACH));
		CASES.put("submit-cancel", exact(owners("A", "directA"), Map.of()));
		CASES.put("futuretask-by-a", exact(owners("A", "directA", "B", "directB,call"), Map.of()));
		CASES.put("schedule-once", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("schedule-periodic", exact(owners("A", "directA,worker", "B", "directB,call"), Map.of()));
		CASES.put("cached-reuse", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("queue-subclass", exact(owners("A", "directA,worker"), Map.of("A", 1)));
		CASES.put("before-execute-polls", exact(A_WORKER_B_DIRECT, Map.of("A", 1)));
		CASES.put("single-thread", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("single-thread-scheduled", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("unconfigurable-forkjoin", new Expect(owners("A", "directA,worker"), Map.of("A", 1), true, true, List.of()));
		CASES.put("unconfigurable-application", new Expect(owners("A", "directA,worker"), Map.of("A", 1), true, true, List.of()));
		CASES.put("release-abq", exact(owners("A", "directA"), Map.of()));
		CASES.put("release-lbq", exact(owners("A", "directA"), Map.of()));
		CASES.put("release-scheduled", exact(owners("A", "directA"), Map.of()));
		CASES.put("consumer-releases", exact(owners("A", "directA"), Map.of()));
		CASES.put("no-application-calls", exact(BOTH_WORKER, ONE_EACH));
		for (String factory : List.of("plain", "runnable")) {
			CASES.put("activation-failure-" + factory + "-first", new Expect(owners("A", "directA", "B", "directB"), Map.of(),
					false, false, List.of("-Dstp.executor.queueOccurrence.testFailActivation=first")));
			// Both attempts fail: the task runs with the thread's old context (A), so the fragment must be rejected.
			CASES.put("activation-failure-" + factory + "-both", new Expect(owners("A", "directA,worker", "B", "directB"), Map.of(),
					false, false, List.of("-Dstp.executor.queueOccurrence.testFailActivation=both")));
		}
		// One of two identical hook sites missing: the mechanism must stay inactive and call sites wrap.
		CASES.put("dropped-site-abq-bulk", new Expect(BOTH_WORKER, ONE_EACH, true, true,
				List.of("-Dstp.executor.queueOccurrence.testDropSite=ArrayBlockingQueue#bulkRemoveModified")));
		CASES.put("dropped-site-sq-poll", new Expect(BOTH_WORKER, ONE_EACH, true, true,
				List.of("-Dstp.executor.queueOccurrence.testDropSite=SynchronousQueue#poll")));
		CASES.put("hook-throws-before", exact(owners("A", "directA,before", "B", "directB,before,worker,after"), Map.of("B", 1)));
		CASES.put("hook-throws-task", exact(owners("A", "directA,before,fail,after", "B", "directB,before,worker,after"), Map.of("B", 1)));
		CASES.put("hook-throws-after", exact(owners("A", "directA,before,fail,after", "B", "directB,before,worker,after"), Map.of("B", 1)));
		CASES.put("terminated-by-a", exact(owners("A", "directA,worker,terminated"), Map.of("A", 1)));
		CASES.put("priority-before-execute-by-a", new Expect(owners("A", "directA,worker,before,after"), Map.of("A", 2), true, true, List.of()));
		CASES.put("invoke-and-reflection", exact(BOTH_WORKER, Map.of("A", 2, "B", 2)));
		// The stage function keeps its registration wrapper, as on main; the pool's owner is B.
		CASES.put("completable-then-apply", new Expect(owners("A", "directA,worker", "B", "directB"), Map.of("A", 1), true, true, List.of()));
		CASES.put("mixed-abq", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("super-schedule", exact(BOTH_WORKER, ONE_EACH));
		CASES.put("unsupported-priority", new Expect(owners("A", "directA,worker"), Map.of("A", 1), true, true, List.of()));
		CASES.put("unknown-occurrence", new Expect(owners("A", "directA"), Map.of(), false, false,
				List.of("-Dstp.executor.queueOccurrence.testSkipHook=LinkedBlockingQueue",
						"-Dstp.executor.queueOccurrence.testForceNoWrap=true")));
		CASES.put("stress", exact(Map.of(), Map.of()));
	}

	static Stream<Arguments> cases() {
		return CASES.keySet().stream().flatMap(name -> Stream.of(Arguments.of(name, false), Arguments.of(name, true)));
	}

	@ParameterizedTest(name = "{0} preload={1}")
	@MethodSource("cases")
	void ownerTravelsWithQueueOccurrence(String scenario, boolean preload) throws Exception {
		Expect expect = CASES.get(scenario);
		Path root = System.getenv("STP_QOCC_EVIDENCE") == null ? temporary : Path.of(System.getenv("STP_QOCC_EVIDENCE"));
		Path out = root.resolve(scenario + "-preload-" + preload);
		assertFalse(Files.exists(out), "fresh output directory");
		Files.createDirectories(out);
		Path agent = Path.of(System.getProperty("stp.agent.jar")).toAbsolutePath();
		Path cli = Path.of(System.getProperty("stp.test.cli.jar")).toAbsolutePath();
		Path classes = Path.of(QueueOccurrenceFixtureMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		String classpath = classes + System.getProperty("path.separator") + agent;
		String fixture = QueueOccurrenceFixtureMain.class.getName();

		Path plain = Files.createDirectories(out.resolve("plain"));
		assertEquals(0, run(List.of(java, "-Xverify:all", "-cp", classpath, fixture, scenario, plain.toString()),
				plain.resolve("process.log")), () -> read(plain.resolve("process.log")));

		Path sources = out.resolve("sources.txt");
		Path fragmentFile = out.resolve("fragment.json");
		Path diagnostic = out.resolve("diagnostic.json");
		Files.writeString(sources, classes + "\n");
		List<String> command = new ArrayList<>(List.of(java, "-Xverify:all", FLAG,
				"-Dstp.executor.queueOccurrence.preload=" + preload));
		command.addAll(expect.properties());
		command.add("-javaagent:" + agent + "=schemaVersion=3;executionTarget=gradle::test;revision=fixture;shardId=queue;"
				+ "runId=queue;includes=example.instrumented.;requireInstrumentation=true;productionSourcesFile=" + sources
				+ ";output=" + diagnostic + ";fragmentOutput=" + fragmentFile);
		command.addAll(List.of("-cp", classpath, fixture, scenario, out.toString()));
		Path log = out.resolve("process.log");
		assertEquals(0, run(command, log), () -> read(log));

		boolean inactive = expect.properties().stream().anyMatch(property -> property.contains(".testDropSite="));
		// An inactive mechanism behaves as main: wrapped tasks replace queued references.
		if (!inactive) assertEquals(read(plain.resolve("behavior.txt")), read(out.resolve("behavior.txt")), "application behaviour");
		assertEquals("wrapped=false\n", read(plain.resolve("wrapping.txt")));
		assertEquals("wrapped=" + expect.wrapped() + "\n", read(out.resolve("wrapping.txt")), "call-site wrapping");

		var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragmentFile));
		String diagnostics = read(diagnostic);
		Map<String, Set<String>> owners = new TreeMap<>(expect.owners());
		Map<String, Integer> counts = new TreeMap<>(expect.workerCounts());
		if (scenario.equals("stress")) {
			for (String line : Files.readAllLines(out.resolve("accepted.txt"))) {
				String[] parts = line.split("=");
				int accepted = Integer.parseInt(parts[1]);
				owners.put(parts[0], accepted == 0 ? Set.of() : Set.of("worker"));
				counts.put(parts[0], accepted);
			}
		}
		Map<String, Set<MethodIdentity>> actual = new TreeMap<>();
		fragment.tests().forEach((identity, coverage) -> actual.put(identity.test().methodName(), coverage.coveredMethods()));
		Map<String, Set<MethodIdentity>> wanted = new TreeMap<>();
		owners.forEach((owner, names) -> wanted.put(owner, methods(names)));
		assertEquals(wanted, actual, "exact target-qualified method sets per owner\n" + diagnostics);
		counts.forEach((owner, count) -> assertEquals(count, ownerCount(diagnostics, owner, "worker()V"),
				"worker hits owned by " + owner));
		String processLog = read(log);
		assertTrue(processLog.contains("LOADED_AGENT=" + agent.toUri().toURL()), processLog);
		boolean testProperties = expect.properties().stream().anyMatch(property -> property.contains(".test"));
		assertEquals(testProperties ? 1 : 0, warnings(processLog), "one warning line for test-only properties\n" + processLog);
		assertTrue(processLog.contains(inactive ? "[stp-queue-occurrence] hooks=inactive"
				: "[stp-queue-occurrence] hooks=active loadedBefore=" + preload), processLog);

		Path pairs = Files.createDirectories(out.resolve("pairs"));
		Files.copy(fragmentFile, pairs.resolve("fragment-queue.json"));
		Set<ExecutableTestIdentity> assigned = new TreeSet<>();
		for (String owner : owners.keySet()) assigned.add(ExecutableTestIdentity.parse("gradle::test::fixture.QueueTests#" + owner));
		Files.write(pairs.resolve("tests-queue.json"), new ExecutableShardAssignmentCodec().serialize(
				new ExecutableShardAssignment(1, fragment.revision(), fragment.shardId(), assigned)));
		Path map = out.resolve("map.json.gz");
		int joined = run(List.of(java, "-jar", cli.toString(), "join-fragments", "--dir", pairs.toString(),
				"--expected-shards", "1", "--output", map.toString()), out.resolve("join.log"));
		if (expect.complete()) {
			assertTrue(fragment.collectionCompleted(), diagnostics);
			assertTrue(fragment.unmapped().isEmpty(), fragment.unmapped().toString());
			assertEquals(0, joined, () -> read(out.resolve("join.log")));
			var published = new ExecutableCoverageMapCodec().read(map);
			assertEquals(fragment.tests(), published.tests());
			assertTrue(published.completeness().isComplete());
		} else {
			assertFalse(fragment.collectionCompleted(), diagnostics);
			String reason = scenario.endsWith("-both") ? "queue occurrence activation failed" : "queue occurrence unknown";
			assertTrue(diagnostics.contains(reason), diagnostics);
			assertNotEquals(0, joined);
			assertFalse(Files.exists(map), "no map for unknown ownership");
		}
	}

	/** Test-only properties must have no effect while the feature flag is off; one warning line is printed. */
	@Test
	void testOnlyPropertiesHaveNoEffectWithoutTheFlag() throws Exception {
		Path out = Files.createDirectories(temporary.resolve("test-properties-flag-off"));
		Path agent = Path.of(System.getProperty("stp.agent.jar")).toAbsolutePath();
		Path cli = Path.of(System.getProperty("stp.test.cli.jar")).toAbsolutePath();
		Path classes = Path.of(QueueOccurrenceFixtureMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		Path sources = out.resolve("sources.txt");
		Files.writeString(sources, classes + "\n");
		// Explicitly off: a command-line property overrides one inherited through JAVA_TOOL_OPTIONS.
		List<String> command = new ArrayList<>(List.of(java, "-Xverify:all", "-Dstp.executor.queueOccurrence=false",
				"-Dstp.executor.queueOccurrence.testSkipHook=LinkedBlockingQueue",
				"-Dstp.executor.queueOccurrence.testDropSite=ArrayBlockingQueue#bulkRemoveModified",
				"-Dstp.executor.queueOccurrence.testForceNoWrap=true",
				"-Dstp.executor.queueOccurrence.testFailActivation=both",
				"-javaagent:" + agent + "=schemaVersion=3;executionTarget=gradle::test;revision=fixture;shardId=queue;"
						+ "runId=queue;includes=example.instrumented.;requireInstrumentation=true;productionSourcesFile=" + sources
						+ ";output=" + out.resolve("diagnostic.json") + ";fragmentOutput=" + out.resolve("fragment.json"),
				"-cp", classes + System.getProperty("path.separator") + agent, QueueOccurrenceFixtureMain.class.getName(),
				"unknown-occurrence", out.toString()));
		Path log = out.resolve("process.log");
		assertEquals(0, run(command, log), () -> read(log));
		String processLog = read(log);
		assertEquals(1, warnings(processLog), processLog);
		assertFalse(processLog.contains("[stp-queue-occurrence] hooks="), "mechanism must not be installed");
		assertEquals("wrapped=true\n", read(out.resolve("wrapping.txt")), "call-site wrapping as on main");
		var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(out.resolve("fragment.json")));
		assertTrue(fragment.collectionCompleted(), read(out.resolve("diagnostic.json")));
		assertEquals(methods(Set.of("directA", "worker")), fragment.tests().get(
				ExecutableTestIdentity.parse("gradle::test::fixture.QueueTests#A")).coveredMethods());
		Path pairs = Files.createDirectories(out.resolve("pairs"));
		Files.copy(out.resolve("fragment.json"), pairs.resolve("fragment-queue.json"));
		Files.write(pairs.resolve("tests-queue.json"), new ExecutableShardAssignmentCodec().serialize(
				new ExecutableShardAssignment(1, fragment.revision(), fragment.shardId(),
						Set.of(ExecutableTestIdentity.parse("gradle::test::fixture.QueueTests#A")))));
		assertEquals(0, run(List.of(java, "-jar", cli.toString(), "join-fragments", "--dir", pairs.toString(),
				"--expected-shards", "1", "--output", out.resolve("map.json.gz").toString()), out.resolve("join.log")));
	}

	static int warnings(String log) {
		return (int) log.lines().filter(line -> line.startsWith("[stp-queue-occurrence] WARNING")).count();
	}

	static Set<MethodIdentity> methods(Set<String> names) {
		Set<MethodIdentity> result = new TreeSet<>();
		for (String name : names) {
			result.add(new MethodIdentity(WORK, name, name.equals("call") ? "()Ljava/lang/String;" : "()V"));
		}
		return result;
	}

	/** Per-owner occurrence count from runtimeEvents; 0 when the owner has no such method. */
	static int ownerCount(String diagnostics, String owner, String method) {
		Matcher test = Pattern.compile("\"testId\"\\s*:\\s*\"" + Pattern.quote(owner) + "\"(.*?)\"metrics\"", Pattern.DOTALL)
				.matcher(diagnostics);
		if (!test.find()) return 0;
		Matcher hit = Pattern.compile("\"method\"\\s*:\\s*\"" + Pattern.quote(WORK + "#" + method)
				+ "\"[^}]*?\"count\"\\s*:\\s*(\\d+)").matcher(test.group(1));
		return hit.find() ? Integer.parseInt(hit.group(1)) : 0;
	}

	static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (Exception missing) {
			return "<unreadable " + file + ": " + missing + ">";
		}
	}

	static int run(List<String> command, Path log) throws Exception {
		Files.writeString(log.resolveSibling(log.getFileName() + ".command.txt"), String.join("\n", command));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(process.waitFor(120, TimeUnit.SECONDS), "bounded JVM");
			return process.exitValue();
		} finally {
			if (process.isAlive()) process.destroyForcibly();
		}
	}
}
