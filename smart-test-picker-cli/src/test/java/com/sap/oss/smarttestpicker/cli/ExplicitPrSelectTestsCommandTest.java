// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.net.URL;
import java.net.URLClassLoader;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapLifecycleState;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.GeneratorProvenance;
import com.sap.oss.smarttestpicker.coverage.model.MapStatistics;
import com.sap.oss.smarttestpicker.coverage.model.MethodIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ShardId;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import com.sap.oss.smarttestpicker.coverage.model.BuildTool;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCompleteness;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventory;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;

import picocli.CommandLine;

class ExplicitPrSelectTestsCommandTest
{
	private static final TestIdentity TEST = new TestIdentity("com.example.ServiceTest", "works");
	@TempDir Path temporary;

	@ParameterizedTest
	@CsvSource({
			"src/test/java/example/Data.java, test source",
			"module/src/test/java/example/DataTest.java, test source",
			"src/main/resources/price.txt, resource",
			"module/src/main/resources/price.txt, resource",
			"src/test/resources/input.txt, resource",
			"module/src/test/resources/Fake.java, resource",
			"pom.xml, build",
			"build.gradle, build",
			"src/main/kotlin/example/Price.kt, source",
			"custom/input.dat, input"
	})
	void unresolvedInputProducesAnActionableStructuredFullSuite(String path, String category) throws Exception {
		Repo repo = repo(); String base = repo.head();
		repo.commitFile("src/main/java/com/example/Service.java", "class Service { int changed; }", "production change");
		repo.commitFile(path, "unaccounted input", "input change");
		String head = repo.head();
		JsonObject result = execute(repo, base, base, base, head, head, 20, List.of(), false);
		assertEquals("FULL_SUITE", status(result));
		String reason = result.get("reason").getAsString();
		assertTrue(reason.contains(path), reason);
		assertTrue(reason.toLowerCase(java.util.Locale.ROOT).contains(category), reason);
		assertEquals(reason, result.getAsJsonObject("selectionOutput").get("reason").getAsString());
		assertTrue(strings(result.getAsJsonObject("selectionOutput"), "selectedExecutableTests").isEmpty());
	}

	@ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = {"all-revisions", "--integration-revision", "--pr-base-revision", "--pr-head-revision", "--map", "--head-inventory"})
	void invalidInputsInvalidateThePreviousExecutableDecision(String omitted) throws Exception {
		assertProductionSelection(false, true);
		Path output = temporary.resolve("production-selection.json");
		assertEquals("SELECTED", status(JsonParser.parseString(Files.readString(output)).getAsJsonObject()));
		Path map = temporary.resolve("production-map.json.gz");
		Path inventory = temporary.resolve("production-inventory.json");
		Path root;
		try (var paths = Files.list(temporary)) {
			root = paths.filter(path -> path.getFileName().toString().startsWith("repo-")).findFirst().orElseThrow();
		}
		var inputs = new java.util.LinkedHashMap<String, String>();
		inputs.put("--map", map.toString()); inputs.put("--head-inventory", inventory.toString());
		inputs.put("--integration-revision", new ExecutableCoverageMapCodec().read(map).revision().value());
		inputs.put("--pr-base-revision", inputs.get("--integration-revision"));
		inputs.put("--pr-head-revision", new ExecutableHeadTestInventoryCodec().read(inventory.toFile()).revision());
		inputs.keySet().removeIf(key -> key.equals(omitted) || (omitted.equals("all-revisions") && key.endsWith("-revision")));
		var args = new java.util.ArrayList<>(List.of("--project-dir", root.toString(), "--output", output.toString()));
		inputs.forEach((key, value) -> { args.add(key); args.add(value); });
		assertEquals(2, new CommandLine(new SelectTestsCommand()).execute(args.toArray(String[]::new)));
		assertFalse(Files.exists(output), "An invalid invocation must remove the previous executable decision");
	}

	@Test void freshAndStaleMapUseCompleteExplicitIntervalIndependentOfWorkspaceHead() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.commitFile("src/main/java/com/example/Service.java", "class Service { int r1; }", "R1");
		String r1 = repo.head();
		repo.commitFile("src/main/java/com/example/Pr.java", "class Pr {}", "R2"); String r2 = repo.head();
		repo.commitFile("src/main/java/com/example/Workspace.java", "class Workspace {}", "R3");

		JsonObject fresh = execute(repo, r1, r1, r1, r2, r2, 10, List.of(), false);
		assertEquals("NONE", status(fresh));
		JsonObject stale = execute(repo, r0, r1, r1, r2, r2, 10, List.of(), false);
		assertEquals("SELECTED", status(stale));
	}

	@Test void stalePrIsBaseOutOfDateWithoutSelectionOutput() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head(); repo.commitText("integration", "E"); String integration = repo.head();
		run(repo.root, "git", "checkout", "--detach", r0); repo.commitText("pr", "P"); String head = repo.head();
		JsonObject result = execute(repo, r0, integration, r0, head, head, 10, List.of(), false);
		assertEquals("BASE_OUT_OF_DATE", status(result));
		assertFalse(result.has("selectionOutput"));
	}

	@Test void inventoryMismatchAndRevisionlessInventoryAreErrors() throws Exception
	{
		Repo repo = repo(); String r1 = repo.head(); repo.commitText("head", "R2"); String r2 = repo.head();
		JsonObject mismatch = execute(repo, r1, r1, r1, r2, r1, 10, List.of(), false);
		assertEquals("ERROR", status(mismatch));
		assertTrue(mismatch.get("reason").getAsString().contains("HEAD_INVENTORY_REVISION_MISMATCH"));
		assertFalse(mismatch.has("selectionOutput"));
		JsonObject legacy = execute(repo, r1, r1, r1, r2, r2, 10, List.of(), true);
		assertEquals("ERROR", status(legacy));
		assertTrue(legacy.get("reason").getAsString().contains("must be a versioned object"));
	}

	@Test void tooOldAndDivergentMapsAreFullSuite() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head(); repo.commitText("r1", "R1"); String r1 = repo.head();
		repo.commitText("r2", "R2"); String r2 = repo.head();
		assertEquals("FULL_SUITE", status(execute(repo, r0, r1, r1, r2, r2, 1, List.of(), false)));
		run(repo.root, "git", "checkout", "--detach", r0); repo.commitText("side", "side");
		String divergent = repo.head(); run(repo.root, "git", "checkout", "--detach", r2);
		assertEquals("FULL_SUITE", status(execute(repo, divergent, r1, r1, r2, r2, 10, List.of(), false)));
	}

	@Test void divergentHeadIsBaseOutOfDateAndTriggerIsFullSuite() throws Exception
	{
		Repo repo = repo(); String base = repo.head();
		repo.commitFile("build.gradle", "plugins {}", "integration"); String integration = repo.head();
		repo.commitText("head", "head"); String head = repo.head();
		assertEquals("FULL_SUITE", status(execute(repo, base, integration, integration, head, head, 10,
				List.of("build.gradle"), false)));
		run(repo.root, "git", "checkout", "--detach", base); repo.commitText("side", "side"); String side = repo.head();
		JsonObject invalid = execute(repo, base, integration, integration, side, side, 10, List.of(), false);
		assertEquals("BASE_OUT_OF_DATE", status(invalid));
		assertFalse(invalid.has("selectionOutput"));
	}

	@Test void schemaThreeInventoryPreservesDistinctMavenModuleOwnership() throws Exception
	{
		Repo repo = repo(); String r0 = repo.head();
		repo.commitFile("module-a/src/main/java/com/example/ProductionA.java", "package com.example; class ProductionA { int changed; }", "R1");
		String r1 = repo.head();
		var a = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.MAVEN, "module-a"), TEST);
		var b = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.MAVEN, "module-b"), TEST);
		Set<ExecutableTestIdentity> tests = Set.of(a, b); ShardId shard = new ShardId("one");
		TestCoverage coverageA = new TestCoverage(Set.of("com.example.ProductionA"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		TestCoverage coverageB = new TestCoverage(Set.of("com.example.ProductionB"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		var complete = new ExecutableCompleteness(tests, tests, Set.of(shard), Set.of(shard), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var map = new ExecutableCoverageMap(3, new CoverageMapRevision(r0), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(a, coverageA, b, coverageB),
				List.of(), List.of(), complete, new MapStatistics(2, 2, 0, 0, 2, 0),
				CoverageMapLifecycleState.PUBLISHED, null);
		Path mapFile = temporary.resolve("executable-map.json");
		new ExecutableCoverageMapCodec().write(map, mapFile);
		Path inventory = temporary.resolve("executable-inventory.json");
		new ExecutableHeadTestInventoryCodec().write(inventory.toFile(), ExecutableHeadTestInventory.atRevision(r1, tests));
		Path output = temporary.resolve("executable-output.json");
		assertEquals(0, new CommandLine(new SelectTestsCommand()).execute("--map", mapFile.toString(),
				"--head-inventory", inventory.toString(), "--project-dir", repo.root.toString(), "--output", output.toString(),
				"--integration-revision", r0, "--pr-base-revision", r0, "--pr-head-revision", r1));
		var selected = JsonParser.parseString(Files.readString(output)).getAsJsonObject()
				.getAsJsonObject("selectionOutput").getAsJsonArray("selectedExecutableTests");
		assertEquals(Set.of(a.toString()), java.util.stream.StreamSupport.stream(selected.spliterator(), false)
				.map(value -> value.getAsString()).collect(java.util.stream.Collectors.toSet()));
	}

	@ParameterizedTest(name = "{0}: {1}")
	@CsvSource({
		"MAVEN, a", "GRADLE, a", "MAVEN, b", "GRADLE, b",
		"MAVEN, both", "GRADLE, both", "MAVEN, shared", "GRADLE, shared",
		"MAVEN, none", "GRADLE, none", "MAVEN, new", "GRADLE, new",
		"MAVEN, new-and-a", "GRADLE, new-and-a", "MAVEN, move", "GRADLE, move",
		"MAVEN, delete", "GRADLE, delete", "MAVEN, unmapped", "GRADLE, unmapped",
		"MAVEN, setup", "GRADLE, setup", "MAVEN, direct-and-setup", "GRADLE, direct-and-setup",
		"MAVEN, missing-container", "GRADLE, missing-container",
		"MAVEN, nested", "GRADLE, nested", "MAVEN, changed-test", "GRADLE, changed-test",
		"MAVEN, stale-inventory", "GRADLE, stale-inventory", "MAVEN, trigger", "GRADLE, trigger"
	})
	void executableSelectionKeepsTargetOwnership(BuildTool tool, String scenario) throws Exception
	{
		Repo repo = repo();
		for (String name : List.of("ProductionA", "ProductionB"))
			repo.commitFile("src/main/java/com/example/" + name + ".java",
					"package com.example; class " + name + " {}", "baseline " + name);
		String base = repo.head();
		var a = new ExecutableTestIdentity(new ExecutionTarget(tool,
				tool == BuildTool.MAVEN ? "module-a" : ":test"), TEST);
		var b = new ExecutableTestIdentity(new ExecutionTarget(tool,
				tool == BuildTool.MAVEN ? "module-b" : ":integrationTest"), TEST);
		Set<ExecutableTestIdentity> baseline = Set.of(a, b);
		Set<ExecutableTestIdentity> head = Set.of(a, b);
		Set<ExecutableTestIdentity> expected = Set.of();
		String changed = null;
		String expectedStatus = "SELECTED";
		switch (scenario) {
			case "a", "nested", "setup", "direct-and-setup" -> { changed = "ProductionA"; expected = Set.of(a); }
			case "b" -> { changed = "ProductionB"; expected = Set.of(b); }
			case "both", "shared" -> { changed = "ProductionA"; expected = Set.of(a, b); }
			case "new" -> { baseline = Set.of(a); expected = Set.of(b); }
			case "new-and-a" -> { baseline = Set.of(a); changed = "ProductionA"; expected = Set.of(a, b); }
			case "move" -> { baseline = Set.of(a); head = Set.of(b); expected = Set.of(b); }
			case "delete" -> { head = Set.of(a); changed = "ProductionB"; expectedStatus = "NONE"; }
			case "unmapped" -> expected = Set.of(b);
			case "changed-test" -> expected = Set.of(a, b);
			case "missing-container" -> { head = Set.of(b); changed = "ProductionA"; expectedStatus = "FULL_SUITE"; }
			case "trigger" -> expectedStatus = "FULL_SUITE";
			case "stale-inventory" -> expectedStatus = "ERROR";
			case "none" -> expectedStatus = "NONE";
			default -> throw new AssertionError(scenario);
		}
		if (changed != null) repo.commitFile("src/main/java/com/example/" + changed + ".java",
				"package com.example; class " + changed + " { int changed; }", "production change");
		if (scenario.equals("both")) repo.commitFile("src/main/java/com/example/ProductionB.java",
				"package com.example; class ProductionB { int changed; }", "second change");
		if (scenario.equals("changed-test")) repo.commitFile("src/test/java/com/example/ServiceTest.java",
				"package com.example; class ServiceTest {}", "test change");
		if (scenario.equals("trigger")) repo.commitFile("build.gradle", "plugins {}", "build change");
		run(repo.root, "git", "commit", "--allow-empty", "-qm", "head");
		String revision = repo.head();
		var mapped = new java.util.TreeMap<ExecutableTestIdentity, TestCoverage>();
		for (var identity : baseline) {
			String production = identity.equals(a) || scenario.equals("shared") ? "ProductionA" : "ProductionB";
			Set<String> classes = Set.of("com.example." + production + (scenario.equals("nested") && identity.equals(a) ? "$Rule" : ""));
			if (identity.equals(a) && Set.of("setup", "missing-container").contains(scenario)) classes = Set.of();
			mapped.put(identity, new TestCoverage(classes, Set.of(), TestOutcome.PASS,
					classes.isEmpty() ? CollectionStatus.COLLECTED_EMPTY : CollectionStatus.COLLECTED_WITH_COVERAGE));
		}
		List<com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest> unmapped = List.of();
		if (scenario.equals("unmapped")) {
			mapped.remove(b);
			unmapped = List.of(new com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest(b,
					com.sap.oss.smarttestpicker.coverage.model.UnmappedReason.COLLECTION_FAILED));
		}
		List<com.sap.oss.smarttestpicker.coverage.model.SetupScope> scopes = List.of();
		if (Set.of("setup", "direct-and-setup", "missing-container").contains(scenario))
			scopes = List.of(new com.sap.oss.smarttestpicker.coverage.model.SetupScope("setup",
					com.sap.oss.smarttestpicker.coverage.model.SetupScopeType.CONTAINER, Set.of("com.example.ProductionA"),
					Set.of(new com.sap.oss.smarttestpicker.coverage.model.TestContainer(TEST.className())), a.target()));
		ShardId shard = new ShardId("one");
		var complete = new ExecutableCompleteness(baseline, baseline, Set.of(shard), Set.of(shard),
				Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var map = new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), mapped, unmapped, scopes, complete,
				new MapStatistics(baseline.size(), mapped.size(), unmapped.size(), scopes.size(), 0, 0),
				CoverageMapLifecycleState.PUBLISHED, null);
		Path mapFile = temporary.resolve("target-map.json.gz");
		new ExecutableCoverageMapCodec().write(map, mapFile);
		try (var input = Files.newInputStream(mapFile)) { assertEquals(0x1f, input.read()); assertEquals(0x8b, input.read()); }
		Path inventory = temporary.resolve("target-inventory.json");
		new ExecutableHeadTestInventoryCodec().write(inventory.toFile(), ExecutableHeadTestInventory.atRevision(
				scenario.equals("stale-inventory") ? base : revision, head));
		Path output = temporary.resolve("target-selection.json");
		assertEquals(0, new CommandLine(new SelectTestsCommand()).execute("--map", mapFile.toString(),
				"--head-inventory", inventory.toString(), "--project-dir", repo.root.toString(), "--output", output.toString(),
				"--integration-revision", base, "--pr-base-revision", base, "--pr-head-revision", revision,
				"--full-suite-trigger", "build.gradle"));
		var result = JsonParser.parseString(Files.readString(output)).getAsJsonObject();
		System.out.println(tool + " " + scenario + ": " + result);
		assertEquals(expectedStatus, status(result));
		if (expectedStatus.equals("ERROR")) { assertFalse(result.has("selectionOutput")); return; }
		var selection = result.getAsJsonObject("selectionOutput");
		assertEquals(expected.stream().sorted().map(Object::toString).toList(), strings(selection, "selectedExecutableTests"));
		assertEquals(expected.isEmpty() ? List.of() : List.of(TEST.toString()), strings(selection, "selectedTests"));
	}

	@Test void nestedProductionChangeSelectsItsExactExecutableOwnerAndExposesFailure() throws Exception
	{
		assertProductionSelection(true, false);
	}

	@Test void mixedDirectAndNestedChangesSelectBothTestsAndExposeNestedFailure() throws Exception
	{
		assertProductionSelection(true, true);
	}

	@Test void unchangedProductionSelectsNoFullyMappedTests() throws Exception
	{
		assertProductionSelection(false, false);
	}

	@Test void directProductionChangeSelectsOnlyItsPassingTest() throws Exception
	{
		assertProductionSelection(false, true);
	}

	private void assertProductionSelection(boolean changePrice, boolean changeTax) throws Exception
	{
		Repo repo = repo();
		for (String name : List.of("Price", "Tax", "PriceTest", "TaxTest"))
		{
			Path path = repo.root.resolve("src/" + (name.endsWith("Test") ? "test" : "main")
					+ "/java/example/" + name + ".java");
			Files.createDirectories(path.getParent());
			try (var resource = getClass().getResourceAsStream("/nested-production/" + name + ".java"))
			{
				Files.copy(java.util.Objects.requireNonNull(resource), path);
			}
		}
		run(repo.root, "git", "add", ".");
		run(repo.root, "git", "commit", "-q", "-m", "Passing production baseline");
		String baseline = repo.head();
		ExecutionTarget target = new ExecutionTarget(BuildTool.GRADLE, ":test");
		var price = new ExecutableTestIdentity(target, new TestIdentity("example.PriceTest", "rule"));
		var tax = new ExecutableTestIdentity(target, new TestIdentity("example.TaxTest", "direct"));
		List<String> allTests = List.of(price.test().toString(), tax.test().toString());
		assertEquals(Set.of(), executeProductionTests(compileProductionFixture(repo), allTests));

		Set<ExecutableTestIdentity> identities = Set.of(price, tax);
		ShardId shard = new ShardId("one");
		var completeness = new ExecutableCompleteness(identities, identities, Set.of(shard), Set.of(shard),
				Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var map = new ExecutableCoverageMap(3, new CoverageMapRevision(baseline), Instant.EPOCH,
				new GeneratorProvenance("test", "ASM", "test", "17"),
				Map.of(price, productionCoverage("example.Price$Rule", "value"),
						tax, productionCoverage("example.Tax", "rate")),
				List.of(), List.of(), completeness, new MapStatistics(2, 2, 0, 0, 2, 2),
				CoverageMapLifecycleState.PUBLISHED, null);
		Path mapFile = temporary.resolve("production-map.json.gz");
		new ExecutableCoverageMapCodec().write(map, mapFile);
		byte[] baselineBytes = Files.readAllBytes(mapFile);
		assertEquals(Set.of("example.Price$Rule"), new ExecutableCoverageMapCodec().read(mapFile)
				.tests().get(price).coveredClasses(), "No outer-class edge may mask the regression");

		List<String> changed = new java.util.ArrayList<>();
		List<String> expectedTests = new java.util.ArrayList<>();
		if (changePrice)
		{
			replaceProductionReturn(repo, "Price", "2");
			changed.add("example.Price");
			expectedTests.add(price.test().toString());
		}
		if (changeTax)
		{
			replaceProductionReturn(repo, "Tax", "Math.abs(-1)");
			changed.add("example.Tax");
			expectedTests.add(tax.test().toString());
		}
		if (changePrice || changeTax)
		{
			run(repo.root, "git", "add", ".");
			run(repo.root, "git", "commit", "-q", "-m", "Change production implementations only");
		}
		String head = repo.head();
		List<String> changedPaths = run(repo.root, "git", "diff", "--name-only", baseline, head).lines().toList();
		assertEquals(changed.stream().map(name -> "src/main/java/" + name.replace('.', '/') + ".java").toList(),
				changedPaths, "Test sources must remain unchanged");
		Path classes = compileProductionFixture(repo);
		Set<String> fullSuiteFailures = executeProductionTests(classes, allTests);
		assertEquals(changePrice ? Set.of(price.test().toString()) : Set.of(), fullSuiteFailures);

		Path inventory = temporary.resolve("production-inventory.json");
		new ExecutableHeadTestInventoryCodec().write(inventory.toFile(),
				ExecutableHeadTestInventory.atRevision(head, identities));
		Path output = temporary.resolve("production-selection.json");
		assertEquals(0, new CommandLine(new SelectTestsCommand()).execute("--map", mapFile.toString(),
				"--head-inventory", inventory.toString(), "--project-dir", repo.root.toString(),
				"--output", output.toString(), "--integration-revision", baseline,
				"--pr-base-revision", baseline, "--pr-head-revision", head));
		JsonObject result = JsonParser.parseString(Files.readString(output)).getAsJsonObject();
		JsonObject selection = result.getAsJsonObject("selectionOutput");
		List<String> selected = strings(selection, "selectedTests");
		Set<String> selectedFailures = executeProductionTests(classes, selected);
		assertAll(
				() -> assertEquals(expectedTests.isEmpty() ? "NONE" : "SELECTED", status(result)),
				() -> assertEquals(expectedTests, selected),
				() -> assertEquals(expectedTests.stream().map(test -> "gradle::test::" + test).toList(),
						strings(selection, "selectedExecutableTests")),
				() -> assertEquals(changed, strings(selection, "changedClasses")),
				() -> assertEquals(fullSuiteFailures, selectedFailures,
						"Selection must expose the same Price regression as the full suite"),
				() -> assertArrayEquals(baselineBytes, Files.readAllBytes(mapFile),
						"Selection must use the existing published map without recollection"));
	}

	private static TestCoverage productionCoverage(String className, String method)
	{
		return new TestCoverage(Set.of(className), Set.of(new MethodIdentity(className, method, "()I")),
				TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
	}

	private static void replaceProductionReturn(Repo repo, String className, String expression) throws Exception
	{
		Path source = repo.root.resolve("src/main/java/example/" + className + ".java");
		String original = Files.readString(source);
		assertTrue(original.contains("return 1;"));
		Files.writeString(source, original.replace("return 1;", "return " + expression + ";"));
	}

	private Path compileProductionFixture(Repo repo) throws Exception
	{
		Path classes = Files.createDirectories(temporary.resolve("classes-" + System.nanoTime()));
		var arguments = new java.util.ArrayList<>(List.of("--release", "17", "-classpath",
				System.getProperty("java.class.path"), "-d", classes.toString()));
		try (var sources = Files.walk(repo.root.resolve("src")))
		{
			sources.filter(path -> path.toString().endsWith(".java")).sorted()
					.map(Path::toString).forEach(arguments::add);
		}
		assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
				arguments.toArray(String[]::new)), "The runnable fixture must compile");
		return classes;
	}

	private Set<String> executeProductionTests(Path classes, List<String> tests) throws Exception
	{
		if (tests.isEmpty()) return Set.of();
		try (var loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, getClass().getClassLoader()))
		{
			var request = LauncherDiscoveryRequestBuilder.request();
			for (String test : tests)
			{
				TestIdentity identity = TestIdentity.parse(test);
				request.selectors(DiscoverySelectors.selectMethod(loader.loadClass(identity.className()), identity.methodName()));
			}
			var listener = new SummaryGeneratingListener();
			var launcher = LauncherFactory.create(LauncherConfig.builder()
					.enableTestExecutionListenerAutoRegistration(false)
					.enableLauncherSessionListenerAutoRegistration(false).build());
			launcher.execute(request.build(), listener);
			var summary = listener.getSummary();
			assertEquals(tests.size(), summary.getTestsFoundCount());
			assertEquals(tests.size(), summary.getTestsStartedCount());
			assertEquals(0, summary.getContainersFailedCount());
			assertEquals(0, summary.getTestsAbortedCount());
			return summary.getFailures().stream().map(failure -> {
				MethodSource source = (MethodSource) failure.getTestIdentifier().getSource().orElseThrow();
				return source.getClassName() + "#" + source.getMethodName();
			}).collect(java.util.stream.Collectors.toSet());
		}
	}

	private static List<String> strings(JsonObject object, String property)
	{
		return java.util.stream.StreamSupport.stream(object.getAsJsonArray(property).spliterator(), false)
				.map(value -> value.getAsString()).toList();
	}

	private JsonObject execute(Repo repo, String mapRevision, String integration, String base, String head,
			String inventoryRevision, int distance, List<String> triggers, boolean legacyInventory) throws Exception
	{
		Path map = temporary.resolve("map-" + System.nanoTime() + ".json");
		new ExecutableCoverageMapCodec().write(map(mapRevision), map);
		Path inventory = temporary.resolve("inventory-" + System.nanoTime() + ".json");
		if (legacyInventory) Files.writeString(inventory, "[\"" + TEST + "\"]");
		else new ExecutableHeadTestInventoryCodec().write(inventory.toFile(),
				ExecutableHeadTestInventory.atRevision(inventoryRevision, List.of(executable(TEST))));
		Path output = temporary.resolve("output-" + System.nanoTime() + ".json");
		java.util.ArrayList<String> args = new java.util.ArrayList<>(List.of("--map", map.toString(),
				"--head-inventory", inventory.toString(), "--project-dir", repo.root.toString(), "--output",
				output.toString(), "--integration-revision", integration, "--pr-base-revision", base,
				"--pr-head-revision", head, "--max-commit-distance", Integer.toString(distance)));
		for (String trigger : triggers) { args.add("--full-suite-trigger"); args.add(trigger); }
		assertEquals(0, new CommandLine(new SelectTestsCommand()).execute(args.toArray(String[]::new)));
		return JsonParser.parseString(Files.readString(output)).getAsJsonObject();
	}

	private static String status(JsonObject output) { return output.get("status").getAsString(); }
	private static ExecutableCoverageMap map(String revision)
	{
		ShardId shard = new ShardId("one"); Set<ExecutableTestIdentity> tests = Set.of(executable(TEST));
		ExecutableCompleteness completeness = new ExecutableCompleteness(tests, tests, Set.of(shard), Set.of(shard), Set.of(),
				Set.of(), Set.of(), Set.of(), Set.of());
		TestCoverage coverage = new TestCoverage(Set.of("com.example.Service"), Set.of(), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		return new ExecutableCoverageMap(3, new CoverageMapRevision(revision), Instant.EPOCH,
				new GeneratorProvenance("test", "test", "test", "17"), Map.of(executable(TEST), coverage), List.of(), List.of(),
				completeness, new MapStatistics(1, 1, 0, 0, 1, 1), CoverageMapLifecycleState.PUBLISHED, null);
	}

	private static ExecutableTestIdentity executable(TestIdentity test) {
		return new ExecutableTestIdentity(ExecutionTarget.parse("gradle::test"), test);
	}

	private Repo repo() throws Exception
	{
		Path root = temporary.resolve("repo-" + System.nanoTime()); Files.createDirectories(root);
		run(root, "git", "init", "-q"); run(root, "git", "config", "user.email", "test@example.com");
		run(root, "git", "config", "commit.gpgsign", "false");
		run(root, "git", "config", "tag.gpgsign", "false");
		run(root, "git", "config", "user.name", "Test");
		Repo repo = new Repo(root); repo.commitFile("README.md", "R0", "R0"); return repo;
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
		private void commitText(String name, String message) throws Exception
		{
			commitFile(name + ".txt", message, message);
		}
		private void commitFile(String relative, String text, String message) throws Exception
		{
			Path path = root.resolve(relative); Files.createDirectories(path.getParent()); Files.writeString(path, text);
			run(root, "git", "add", "."); run(root, "git", "commit", "-q", "-m", message);
		}
		private String head() throws Exception { return run(root, "git", "rev-parse", "HEAD"); }
	}
}
