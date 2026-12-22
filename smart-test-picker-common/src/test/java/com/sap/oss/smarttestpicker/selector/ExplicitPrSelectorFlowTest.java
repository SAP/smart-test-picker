// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapLifecycleState;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.BuildTool;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCompleteness;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.model.GeneratorProvenance;
import com.sap.oss.smarttestpicker.coverage.model.MapStatistics;
import com.sap.oss.smarttestpicker.coverage.model.ShardId;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedReason;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;

class ExplicitPrSelectorFlowTest
{
	private static final TestIdentity TEST = new TestIdentity("com.example.ServiceTest", "works");
	@TempDir Path temporary;

	@ParameterizedTest @ValueSource(strings = {"production", "deleted-production", "test-only", "empty", "build-input"})
	void collectedEmptyUsesTheFrozenProductionDiffAndPreservesFallbacks(String change) throws Exception
	{
		Repo repo = repo();
		repo.write("src/main/java/com/example/Service.java", "package com.example; class Service {}");
		repo.write("src/test/java/com/example/ServiceTest.java", "package com.example; class ServiceTest {}");
		repo.commit("base sources"); String base = repo.head();
		switch (change) {
			case "production" -> repo.write("src/main/java/com/example/Service.java", "package com.example; class Service { int value; }");
			case "deleted-production" -> Files.delete(repo.root.resolve("src/main/java/com/example/Service.java"));
			case "test-only" -> repo.write("src/test/java/com/example/ServiceTest.java", "package com.example; class ServiceTest { int value; }");
			case "build-input" -> repo.write("build.gradle", "plugins { id 'java' }");
			default -> { }
		}
		if (!change.equals("empty")) repo.commit("change " + change);
		String head = repo.head();
		var empty = new ExecutableTestIdentity(ExecutionTarget.parse("maven:other"), new TestIdentity("example.EmptyTest", "rejectsNull", "java.lang.String"));
		var direct = executable();
		var expected = Set.of(empty, direct);
		var complete = new ExecutableCompleteness(expected, expected, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var map = new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(
					empty, new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_EMPTY),
					direct, new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE)),
				List.of(), List.of(), complete, new MapStatistics(2, 1, 0, 0, 1, 0), CoverageMapLifecycleState.PUBLISHED, null);
		Path file = repo.root.resolve("map.json.gz");
		new ExecutableCoverageMapCodec().write(map, file);
		var result = new ExplicitPrSelectorFlow().selectExecutable(file.toFile(), repo.root.toFile(),
				ExecutableHeadTestInventory.atRevision(head, expected), base, base, head, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status(), result.reason());
		var output = result.output().orElseThrow();
		switch (change) {
			case "empty" -> {
				assertEquals("NONE", output.getStatus());
				assertEquals(List.of(), output.getSelectedExecutableTests());
			}
			case "build-input" -> assertFullSuite(result);
			case "test-only" -> assertEquals(List.of(direct.toString()), output.getSelectedExecutableTests());
			default -> assertEquals(expected.stream().sorted().map(Object::toString).toList(), output.getSelectedExecutableTests());
		}
	}

	@Test void executableSelectionWorksWithoutTheLogicalMapDecoder() throws Exception
	{
		Repo repo = repo(); String base = repo.head();
		repo.write("src/main/java/com/example/Service.java", "package com.example; class Service {}");
		repo.commit("production change"); String head = repo.head();
		try (var loader = new java.net.URLClassLoader(new java.net.URL[] {
				ExplicitPrSelectorFlow.class.getProtectionDomain().getCodeSource().getLocation(),
				getClass().getProtectionDomain().getCodeSource().getLocation()}, getClass().getClassLoader()) {
			@Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.equals("com.sap.oss.smarttestpicker.coverage.serialization.CoverageMapCodec"))
					throw new ClassNotFoundException("Retired logical map decoder is unavailable");
				if (!name.startsWith("com.sap.oss.smarttestpicker.")) return super.loadClass(name, resolve);
				synchronized (getClassLoadingLock(name)) {
					Class<?> value = findLoadedClass(name);
					if (value == null) value = findClass(name);
					if (resolve) resolveClass(value);
					return value;
				}
			}
		}) {
			var call = loader.loadClass(ExecutableSelectionCall.class.getName()).getMethod("select", Path.class, String.class, String.class);
			assertEquals("SELECTED:[gradle::test::com.example.ServiceTest#works]", call.invoke(null, repo.root, base, head));
		}
	}

	/** Executes the public API in a runtime that cannot load the retired decoder. */
	public static final class ExecutableSelectionCall {
		public static String select(Path root, String base, String head) throws Exception {
			var test = new ExecutableTestIdentity(ExecutionTarget.parse("gradle::test"), TEST);
			var shard = new ShardId("one");
			var complete = new ExecutableCompleteness(Set.of(test), Set.of(test), Set.of(shard), Set.of(shard),
					Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
			var coverage = new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
			var map = new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
					new GeneratorProvenance("test", "test", "test", "17"), Map.of(test, coverage), List.of(), List.of(),
					complete, new MapStatistics(1, 1, 0, 0, 1, 0), CoverageMapLifecycleState.PUBLISHED, null);
			Path file = root.resolve("native-map.json.gz");
			new ExecutableCoverageMapCodec().write(map, file);
			var result = new ExplicitPrSelectorFlow().selectExecutable(file.toFile(), root.toFile(),
					ExecutableHeadTestInventory.atRevision(head, Set.of(test)), base, base, head, 10, List.of());
			var output = result.output().orElseThrow(() -> new AssertionError(result.reason()));
			return output.getStatus() + ":" + output.getSelectedExecutableTests();
		}
	}

	@Test void freshExplicitPrBindsMapAndExplicitHead() throws Exception
	{
		Repo repo = repo(); String r1 = repo.head();
		repo.write("src/main/java/com/example/Head.java", "class Head {}"); repo.commit("R2"); String r2 = repo.head();
		ExplicitPrSelectionResult result = select(repo, r1, r1, r1, r2, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status());
		ExecutableSelectionContext context = result.executableContext().orElseThrow();
		assertEquals(r1, context.map().revision().value());
		assertEquals(r2, context.headRevision());
	}

	@Test void schemaV3MapPreservesTaskAwareIdentityInExplicitSelection() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.write("src/main/java/com/example/Service.java", "package com.example; class Service { void changed() {} }");
		repo.commit("R1"); String r1 = repo.head();
		var executable = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.GRADLE, ":spring-core:test"), TEST);
		var shard = new ShardId("one");
		var completeness = new ExecutableCompleteness(Set.of(executable), Set.of(executable), Set.of(shard),
				Set.of(shard), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var coverage = new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		var map = new ExecutableCoverageMap(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision(r0), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(executable, coverage), List.of(),
				List.of(), completeness, new MapStatistics(1, 1, 0, 0, 1, 0),
				CoverageMapLifecycleState.PUBLISHED, null);
		Path mapFile = repo.root.resolve("schema-v3-map.json");
		new ExecutableCoverageMapCodec().write(map, mapFile);
		Path legacyInventory = repo.root.resolve("invalid-inventory.json");
		Files.writeString(legacyInventory, "[\"com.example.ServiceTest#works\"]");
		var invalid = new ExplicitPrSelectorFlow().selectFiles(mapFile.toFile(), legacyInventory.toFile(), repo.root.toFile(),
				r0, r0, r1, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.ERROR, invalid.status());
		assertTrue(invalid.output().isEmpty());
		ExplicitPrSelectionResult result = new ExplicitPrSelectorFlow().selectExecutable(mapFile.toFile(), repo.root.toFile(),
				ExecutableHeadTestInventory.atRevision(r1, List.of(executable)), r0, r0, r1, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status());
		assertEquals("SELECTED", result.output().orElseThrow().getStatus());
		assertEquals(List.of(TEST.toString()), result.output().orElseThrow().getSelectedTests());
		assertEquals(List.of(executable.toString()), result.output().orElseThrow().getSelectedExecutableTests());
	}

	@Test void schemaV3FailedOccurrenceSelectsLogicalIdentityDespiteMissingUnreachedEdge() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.write("src/main/java/com/example/Later.java", "package com.example; class Later { void changed() {} }");
		repo.commit("change unreached production B"); String r1 = repo.head();
		var targetA = new ExecutionTarget(BuildTool.GRADLE, ":targetA:test");
		var targetB = new ExecutionTarget(BuildTool.GRADLE, ":targetB:test");
		var failed = new ExecutableTestIdentity(targetA, TEST);
		var passed = new ExecutableTestIdentity(targetB, TEST);
		var shard = new ShardId("one");
		var completeness = new ExecutableCompleteness(Set.of(failed, passed), Set.of(failed, passed), Set.of(shard),
				Set.of(shard), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var observedOnlyA = new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		var map = new ExecutableCoverageMap(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision(r0), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(passed, observedOnlyA),
				List.of(new ExecutableUnmappedTest(failed, UnmappedReason.FAILED)), List.of(), completeness,
				new MapStatistics(2, 1, 1, 0, 1, 0), CoverageMapLifecycleState.PUBLISHED, null);
		Path mapFile = repo.root.resolve("failed-schema-v3-map.json");
		new ExecutableCoverageMapCodec().write(map, mapFile);

		var result = new ExplicitPrSelectorFlow().selectExecutable(mapFile.toFile(), repo.root.toFile(),
				ExecutableHeadTestInventory.atRevision(r1, List.of(failed, passed)), r0, r0, r1, 10, List.of());
		assertEquals("SELECTED", result.output().orElseThrow().getStatus());
		assertEquals(List.of(TEST.toString()), result.output().orElseThrow().getSelectedTests());
		assertEquals(List.of(failed.toString()), result.output().orElseThrow().getSelectedExecutableTests());
		assertEquals("FAILED", result.output().orElseThrow().getUnmappedTests().get(failed.toString()));
	}

	@Test void staleMapDiffIncludesIntegrationAndPrChangesAndIgnoresWorkspace() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.write("src/main/java/com/example/Integration.java", "class Integration {}"); repo.commit("R1"); String r1 = repo.head();
		repo.write("src/main/java/com/example/PullRequest.java", "class PullRequest {}"); repo.commit("R2"); String r2 = repo.head();
		repo.write("src/main/java/com/example/WorkspaceOnly.java", "class WorkspaceOnly {}"); repo.commit("workspace");
		repo.write("src/main/java/com/example/Untracked.java", "class Untracked {}");

		ExplicitPrSelectionResult result = select(repo, r0, r1, r1, r2, 10, List.of());
		ExecutableSelectionContext context = result.executableContext().orElseThrow();
		assertEquals(Set.of("com.example.Integration", "com.example.PullRequest"), context.changedClasses());
		assertEquals(r2, context.headRevision());
		assertFalse(context.changedPaths().contains("src/main/java/com/example/WorkspaceOnly.java"));
		assertFalse(context.changedPaths().contains("src/main/java/com/example/Untracked.java"));
	}

	@Test void stalePrIsDistinctAndHasNoSelectionOutput() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head(); repo.commitFile("integration", "E"); String integration = repo.head();
		run(repo.root, "git", "checkout", "--detach", r0); repo.commitFile("pr", "P"); String head = repo.head();
		ExplicitPrSelectionResult result = select(repo, r0, integration, r0, head, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.BASE_OUT_OF_DATE, result.status());
		assertTrue(result.output().isEmpty());
		assertTrue(result.executableContext().isEmpty());
	}

	@Test void tooOldMapAndDivergentMapFailOpen() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head(); repo.commitFile("r1", "R1"); String r1 = repo.head();
		repo.commitFile("r2", "R2"); String r2 = repo.head();
		assertFullSuite(select(repo, r0, r1, r1, r2, 1, List.of()));

		run(repo.root, "git", "checkout", "--detach", r0);
		repo.commitFile("side", "side"); String divergent = repo.head();
		run(repo.root, "git", "checkout", "--detach", r2);
		assertFullSuite(select(repo, divergent, r1, r1, r2, 10, List.of()));
	}

	@Test void divergentHeadIsBaseOutOfDate() throws Exception
	{
		Repo repo = repo(); String base = repo.head(); repo.commitFile("integration", "integration"); String integration = repo.head();
		run(repo.root, "git", "checkout", "--detach", base); repo.commitFile("side", "head"); String side = repo.head();
		ExplicitPrSelectionResult result = select(repo, base, integration, integration, side, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.BASE_OUT_OF_DATE, result.status());
		assertTrue(result.output().isEmpty());
	}

	@Test void triggerBetweenMapAndIntegrationCoversWholeInterval() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.write("build.gradle", "plugins {}"); repo.commit("R1"); String r1 = repo.head();
		repo.commitFile("head", "R2"); String r2 = repo.head();
		assertFullSuite(select(repo, r0, r1, r1, r2, 10, List.of("build.gradle")));
	}

	@Test void rejectsInventoryFromIntegrationRevision() throws Exception
	{
		Repo repo = repo(); String r1 = repo.head(); repo.commitFile("head", "R2"); String r2 = repo.head();
		ExplicitPrSelectionResult result = select(repo, r1, r1, r1, r2, r1, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.ERROR, result.status());
		assertEquals("HEAD_INVENTORY_REVISION_MISMATCH: inventory revision does not equal prHeadRevision",
				result.reason());
		assertTrue(result.output().isEmpty());
	}

	@Test void rejectsInventoryFromLaterRevision() throws Exception
	{
		Repo repo = repo(); String r1 = repo.head(); repo.commitFile("head", "R2"); String r2 = repo.head();
		repo.commitFile("later", "R3"); String r3 = repo.head();
		ExplicitPrSelectionResult result = select(repo, r1, r1, r1, r2, r3, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.ERROR, result.status());
		assertTrue(result.output().isEmpty());
	}

	@Test void rejectsSymbolicAndUnresolvedInventoryRevisions() throws Exception
	{
		Repo repo = repo(); String head = repo.head();
		ExplicitPrSelectionResult symbolic = select(repo, head, head, head, head, "HEAD", 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.ERROR, symbolic.status());
		assertTrue(symbolic.reason().startsWith("HEAD_INVENTORY_REVISION_MISMATCH"));
		ExplicitPrSelectionResult unresolved = select(repo, head, head, head, head, "does-not-exist", 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.ERROR, unresolved.status());
		assertTrue(unresolved.reason().startsWith("HEAD_INVENTORY_REVISION_MISMATCH"));
	}

	@Test void explicitInventoryCanMatchHeadThatIsNotWorkspaceHead() throws Exception
	{
		Repo repo = repo(); String r1 = repo.head(); repo.commitFile("head", "R2"); String r2 = repo.head();
		repo.commitFile("workspace", "workspace");
		ExplicitPrSelectionResult result = select(repo, r1, r1, r1, r2, r2, 10, List.of());
		assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status());
		assertEquals(r2, result.executableContext().orElseThrow().headRevision());
	}

	private ExplicitPrSelectionResult select(Repo repo, String map, String integration, String base, String head,
			int distance, List<String> triggers) throws Exception
	{
		return select(repo, map, integration, base, head, head, distance, triggers);
	}
	private ExplicitPrSelectionResult select(Repo repo, String map, String integration, String base, String head,
			String inventoryRevision, int distance, List<String> triggers) throws Exception
	{
		Path mapFile = repo.root.resolve("map-" + System.nanoTime() + ".json");
		new ExecutableCoverageMapCodec().write(map(map), mapFile);
		return new ExplicitPrSelectorFlow().selectExecutable(mapFile.toFile(), repo.root.toFile(),
				ExecutableHeadTestInventory.atRevision(inventoryRevision, List.of(executable())), integration, base, head, distance, triggers);
	}
	private static void assertFullSuite(ExplicitPrSelectionResult result)
	{
		assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status());
		assertEquals("FULL_SUITE", result.output().orElseThrow().getStatus());
	}
	private Repo repo() throws Exception
	{
		Path root = temporary.resolve("repo-" + System.nanoTime()); Files.createDirectories(root);
		run(root, "git", "init", "-q"); run(root, "git", "config", "user.email", "test@example.com");
		run(root, "git", "config", "commit.gpgsign", "false");
		run(root, "git", "config", "tag.gpgsign", "false");
		run(root, "git", "config", "user.name", "Test");
		Repo repo = new Repo(root); repo.write("README.md", "R0"); repo.commit("R0"); return repo;
	}
	private static ExecutableCoverageMap map(String revision)
	{
		ShardId shard = new ShardId("one");
		ExecutableCompleteness completeness = new ExecutableCompleteness(Set.of(executable()), Set.of(executable()), Set.of(shard), Set.of(shard),
				Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		TestCoverage coverage = new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		return new ExecutableCoverageMap(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision(revision), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(executable(), coverage), List.of(), List.of(),
				completeness, new MapStatistics(1, 1, 0, 0, 1, 1), CoverageMapLifecycleState.PUBLISHED, null);
	}
	private static ExecutableTestIdentity executable() {
		return new ExecutableTestIdentity(ExecutionTarget.parse("gradle::test"), TEST);
	}
	private static String run(Path directory, String... command) throws Exception
	{
		Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (process.waitFor() != 0) throw new AssertionError(String.join(" ", command) + ": " + output);
		return output.trim();
	}
	private static final class Repo
	{
		private final Path root;
		private Repo(Path root) { this.root = root; }
		private void write(String relative, String text) throws Exception
		{
			Path path = root.resolve(relative); Files.createDirectories(path.getParent()); Files.writeString(path, text);
		}
		private void commit(String message) throws Exception
		{
			run(root, "git", "add", "."); run(root, "git", "commit", "-q", "-m", message);
		}
		private void commitFile(String name, String message) throws Exception { write(name + ".txt", message); commit(message); }
		private String head() throws Exception { return run(root, "git", "rev-parse", "HEAD"); }
	}
}
