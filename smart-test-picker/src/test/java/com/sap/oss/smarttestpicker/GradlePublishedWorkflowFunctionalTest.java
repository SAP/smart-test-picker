// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.ExecutableTestSharder;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import org.gradle.testkit.runner.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Real collection and CLI publication, followed by native selection and concrete test execution. */
class GradlePublishedWorkflowFunctionalTest {
    @TempDir Path temporary;
    private Path root;
    private Path evidence;
    private String base;
    private int invocation;
    private static final Set<String> BOTH = Set.of("a", "b");

    @ParameterizedTest(name = "unresolved input workflow: {0}")
    @ValueSource(strings = {"none", "tax", "helper", "resource", "tax-helper", "tax-resource", "passing-resource"})
    void unresolvedInputsCannotHideFailuresInPublishedWorkflow(String scenario) throws Exception {
        changeSafetyFixture();
        base = git("rev-parse", "HEAD");
        var all = Set.of("gradle::test::example.HelperTest#helper", "gradle::test::example.ResourceTest#resource",
                "gradle::test::example.TaxTest#direct");
        assertEquals(0, safetyGradle("generateGradleExecutableHeadTestInventory", "-Dstp.revision=" + base).exit());
        Path inventory = root.resolve("build/executable-head-test-inventory.json");
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        assertEquals(all, strings(head.runnableTests()));
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), head.runnableTests()), 1);
        var entry = plan.assignments().entrySet().iterator().next();
        Path pairs = Files.createDirectories(evidence.resolve("pairs"));
        Path assignment = pairs.resolve("tests-one.json");
        Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, plan.revision(), entry.getKey(), entry.getValue())));
        var mapping = safetyGradle("generateSmartTestMapping", "-Dstp.revision=" + base,
                "-Dstp.shardId=" + entry.getKey().value(), "-Dstp.executableAssignment=" + assignment);
        assertEquals(0, mapping.exit(), mapping.output());
        Files.copy(root.resolve("build/stp/executable-fragment.json"), pairs.resolve("fragment-one.json"));
        Path map = evidence.resolve("published.json.gz");
        cli("join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", map.toString());
        var publication = new ExecutableCoverageMapCodec().read(map);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, publication.lifecycleState());
        assertTrue(publication.completeness().isComplete());
        assertEquals(all, strings(publication.tests().keySet()));
        assertTrue(publication.unmapped().isEmpty());
        assertTrue(publication.tests().values().stream().allMatch(c -> c.outcome() == TestOutcome.PASS
                && c.collectionStatus() == CollectionStatus.COLLECTED_WITH_COVERAGE));
        byte[] original = Files.readAllBytes(map);

        if (scenario.equals("passing-resource")) {
            write("src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
            git("add", "."); git("commit", "-qm", "seed precise selection");
            String seed = git("rev-parse", "HEAD");
            assertEquals(0, safetyGradle("selectTests", "-Dfixture.base=" + base, "-Dfixture.head=" + seed, "-Dfixture.map=" + map).exit());
            Files.deleteIfExists(root.resolve("build/executed.txt")); clearNestedReports();
            var execution = safetyGradle("smartTest", "-Dfixture.base=" + base, "-Dfixture.head=" + seed, "-Dfixture.map=" + map);
            assertEquals(0, execution.exit(), execution.output());
            assertEquals(List.of("gradle::test::example.TaxTest#direct"), nestedExecutions());
            git("checkout", "--detach", base);
        }
        if (scenario.startsWith("tax"))
            write("src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
        boolean helper = scenario.contains("helper"), resource = scenario.contains("resource");
        boolean failing = helper || (resource && !scenario.equals("passing-resource"));
        String path = helper ? "src/test/java/example/Data.java" : "src/main/resources/price.txt";
        if (helper) write(path, "package example; class Data { static int value() { return 2; } }\n");
        if (resource) write(path, failing ? "2\n" : " 1\n");
        git("add", "."); git("commit", "--allow-empty", "-qm", "independent head " + scenario);
        String revision = git("rev-parse", "HEAD");
        Files.deleteIfExists(root.resolve("build/executed.txt")); clearNestedReports();
        var full = safetyGradle("test");
        assertEquals(failing, full.exit() != 0, full.output());
        assertEquals(all.stream().sorted().toList(), nestedExecutions());
        Set<String> failures = nestedFailures();
        assertEquals(failing ? Set.of("gradle::test::example." + (helper ? "HelperTest#helper" : "ResourceTest#resource")) : Set.of(), failures);
        assertEquals(resource && failing ? "2" : "1", Files.readString(root.resolve("build/resources/main/price.txt")).trim());
        if (failing) assertTrue(Files.readString(root.resolve("build/test-results/test/TEST-example."
                + (helper ? "HelperTest" : "ResourceTest") + ".xml")).contains("expected: &lt;1&gt; but was: &lt;2&gt;"));

        var selection = safetyGradle("selectTests", "-Dfixture.base=" + base, "-Dfixture.head=" + revision, "-Dfixture.map=" + map);
        assertEquals(0, selection.exit(), selection.output());
        assertEquals(all, strings(new ExecutableHeadTestInventoryCodec().read(inventory.toFile()).runnableTests()));
        Path cliResult = evidence.resolve("cli-selection.json");
        cli("select-tests", "--map", map.toString(), "--project-dir", root.toString(), "--head-inventory", inventory.toString(),
                "--integration-revision", base, "--pr-base-revision", base, "--pr-head-revision", revision, "--output", cliResult.toString());
        Files.deleteIfExists(root.resolve("build/executed.txt")); clearNestedReports();
        var execution = safetyGradle("smartTest", "-Dfixture.base=" + base, "-Dfixture.head=" + revision, "-Dfixture.map=" + map);
        var decision = JsonParser.parseString(Files.readString(root.resolve("build/selected-tests.json"))).getAsJsonObject();
        var executions = nestedExecutions();
        System.out.println("CHANGE-SAFETY " + scenario + " fullExit=" + full.exit() + " selectedExit=" + execution.exit()
                + " decision=" + decision + " executions=" + executions + " fullFailures=" + failures + " selectedFailures=" + nestedFailures());
        assertArrayEquals(original, Files.readAllBytes(map));
        assertEquals(resource && failing ? "2" : "1", Files.readString(root.resolve("build/resources/main/price.txt")).trim());
        String expected = helper || resource ? "FULL_SUITE" : scenario.equals("tax") ? "SELECTED" : "NONE";
        assertAll(
                () -> assertEquals(expected, decision.get("status").getAsString()),
                () -> assertEquals(expected, JsonParser.parseString(Files.readString(cliResult)).getAsJsonObject()
                        .getAsJsonObject("selectionOutput").get("status").getAsString()),
                () -> assertEquals(failing, execution.exit() != 0, execution.output()),
                () -> assertEquals(failures, nestedFailures()),
                () -> { if (helper || resource) assertTrue(decision.get("reason").getAsString().contains(path), decision.toString()); }
        );
        assertEquals(helper || resource ? all.stream().sorted().toList() : scenario.equals("tax")
                ? List.of("gradle::test::example.TaxTest#direct") : List.of(), executions);
        if (failing) assertTrue(Files.readString(root.resolve("build/test-results/test/TEST-example."
                + (helper ? "HelperTest" : "ResourceTest") + ".xml")).contains("expected: &lt;1&gt; but was: &lt;2&gt;"));
    }

    private void changeSafetyFixture() throws Exception {
        nestedFixture("unchanged");
        for (String file : List.of("src/main/java/example/Other.java", "src/main/java/example/Unrelated.java",
                "src/test/java/example/OuterTest.java", "src/test/java/example/UnrelatedTest.java")) Files.delete(root.resolve(file));
        write("settings.gradle", "pluginManagement { repositories { maven { url = uri('"
                + Path.of(System.getProperty("stp.test.maven.repository")).toUri() + "') }; mavenCentral() } }\nrootProject.name='change-safety'\n");
        Path build = root.resolve("build.gradle");
        Files.writeString(build, Files.readString(build).replace("id 'com.sap.oss.smart-test-picker'",
                "id 'com.sap.oss.smart-test-picker' version '" + System.getProperty("stp.test.version") + "'"));
        write("src/main/java/example/Price.java", """
                package example;
                class Price {
                    static int identity(int value) { return value; }
                    static int read() throws Exception {
                        try (var input = Price.class.getResourceAsStream("/price.txt")) {
                            return Integer.parseInt(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
                        }
                    }
                }
                """);
        write("src/test/java/example/Data.java", "package example; class Data { static int value() { return 1; } }\n");
        write("src/main/resources/price.txt", "1\n");
        for (String type : List.of("HelperTest", "ResourceTest")) {
            String method = type.equals("HelperTest") ? "helper" : "resource";
            String call = type.equals("HelperTest") ? "Price.identity(Data.value())" : "Price.read()";
            write("src/test/java/example/" + type + ".java",
                    "package example; import org.junit.jupiter.api.Test; import static org.junit.jupiter.api.Assertions.*; class " + type + " { "
                            + nestedMethod(type, method, "assertEquals(1, " + call + ");") + "}\n");
        }
        git("add", "."); git("commit", "-qm", "passing change-safety baseline");
    }

    private record SafetyProcess(int exit, String output) {}

    private SafetyProcess safetyGradle(String... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("stp.test.source.root"), "gradlew").toString(),
                "--console=plain", "--no-configuration-cache", "--no-build-cache", "--rerun-tasks"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        Files.writeString(evidence.resolve("process-" + (++invocation) + ".log"), command + "\nexit=" + exit + "\n" + output);
        return new SafetyProcess(exit, output);
    }

    @ParameterizedTest(name = "nested source workflow: {0}")
    @ValueSource(strings = {"unchanged", "tax", "nested", "mixed", "setup", "deep"})
    void nestedSourceChangesExecuteExactlyThePublishedSelection(String scenario) throws Exception {
        nestedFixture(scenario);
        base = git("rev-parse", "HEAD");
        gradle(false, "generateGradleExecutableHeadTestInventory", "-Dstp.revision=" + base);
        Path inventory = root.resolve("build/executable-head-test-inventory.json");
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        Set<String> all = nestedIdentities(scenario, true);
        assertEquals(all, strings(head.runnableTests()));
        Path pairs = Files.createDirectories(evidence.resolve("pairs"));
        Path assignment = pairs.resolve("tests-one.json");
        Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, new CoverageMapRevision(base), new ShardId("one"), head.runnableTests())));
        gradle(false, "generateSmartTestMapping", "-Dstp.revision=" + base,
                "-Dstp.shardId=one", "-Dstp.executableAssignment=" + assignment);
        Path raw = root.resolve("build/stp/executable-fragment.json");
        var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(raw));
        assertEquals(all, strings(fragment.tests().keySet()));
        assertTrue(fragment.unmapped().isEmpty()); assertTrue(fragment.collectionCompleted());
        assertTrue(fragment.tests().get(ExecutableTestIdentity.parse("gradle::test::example.OuterTest$Inner#nested"))
                .coveredClasses().contains("example.Other"));
        Files.copy(raw, pairs.resolve("fragment-one.json"));
        Path map = evidence.resolve("published.json.gz");
        cli("join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", map.toString());
        byte[] published = Files.readAllBytes(map);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, new ExecutableCoverageMapCodec().read(map).lifecycleState());

        if (scenario.equals("tax") || scenario.equals("mixed"))
            write("src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
        if (scenario.equals("nested") || scenario.equals("mixed"))
            replaceNested("assertEquals(1, Other.value())", "assertEquals(2, Other.value())");
        if (scenario.equals("setup")) replaceNested("int expected = 1", "int expected = Math.abs(-1)");
        if (scenario.equals("deep")) replaceNested(nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(1, Other.value());"),
                nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(2, Other.value());"));
        git("add", "."); git("commit", "--allow-empty", "-qm", "head " + scenario);
        String current = git("rev-parse", "HEAD");
        boolean failing = Set.of("nested", "mixed", "deep").contains(scenario);
        Files.deleteIfExists(root.resolve("build/executed.txt"));
        gradle(failing, "test", "--rerun-tasks", "--no-build-cache");
        assertEquals(all.stream().sorted().toList(), nestedExecutions());
        Set<String> failures = nestedFailures();
        Set<String> expectedFailures = failing ? Set.of("gradle::test::example.OuterTest$Inner#nested") : Set.of();
        if (scenario.equals("deep")) expectedFailures = Set.of("gradle::test::example.OuterTest$Inner$Deep#leaf");
        assertEquals(expectedFailures, failures);
        var options = List.of("-Dfixture.base=" + base, "-Dfixture.head=" + current,
                "-Dfixture.map=" + map, "--configuration-cache", "--configuration-cache-problems=fail", "--rerun-tasks");
        Set<String> expected = nestedIdentities(scenario, false);
        // Check a real cache hit for both selection and the original Test task execution.
        for (int attempt = 0; attempt < 2; attempt++) {
            var selection = task("selectTests", false, options);
            assertCache(selection, true, attempt == 0 ? "stored" : "reused");
            var json = JsonParser.parseString(Files.readString(root.resolve("build/selected-tests.json"))).getAsJsonObject();
            Set<String> actual = new TreeSet<>(); json.getAsJsonArray("selectedExecutableTests").forEach(v -> actual.add(v.getAsString()));
            System.out.println("NESTED " + scenario + " selected=" + actual + " fullFailures=" + failures);
            assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", json.get("status").getAsString());
            assertEquals(expected, actual);
            Path cliResult = evidence.resolve("cli-selection.json");
            cli("select-tests", "--map", map.toString(), "--project-dir", root.toString(),
                    "--head-inventory", inventory.toString(), "--integration-revision", base,
                    "--pr-base-revision", base, "--pr-head-revision", current, "--output", cliResult.toString());
            var cliJson = JsonParser.parseString(Files.readString(cliResult)).getAsJsonObject().getAsJsonObject("selectionOutput");
            Set<String> cliIds = new TreeSet<>(); cliJson.getAsJsonArray("selectedExecutableTests").forEach(v -> cliIds.add(v.getAsString()));
            assertEquals(expected, cliIds);
            Files.deleteIfExists(root.resolve("build/executed.txt"));
            clearNestedReports();
            var execution = task("smartTest", failing, options);
            assertCache(execution, true, attempt == 0 ? "stored" : "reused");
            assertEquals(expected.stream().sorted().toList(), nestedExecutions());
            assertEquals(failures, nestedFailures(), "Selected execution must expose the same failures as the full suite");
            assertArrayEquals(published, Files.readAllBytes(map));
        }
    }

    private Set<String> nestedIdentities(String scenario, boolean all) {
        Set<String> tests = new TreeSet<>();
        if (all || Set.of("tax", "mixed").contains(scenario)) tests.add("gradle::test::example.TaxTest#direct");
        if (all) tests.add("gradle::test::example.UnrelatedTest#unrelated");
        if (all || Set.of("nested", "mixed", "setup", "deep").contains(scenario)) tests.add("gradle::test::example.OuterTest$Inner#nested");
        if (Set.of("setup", "deep").contains(scenario)) for (String id : List.of("OuterTest#direct", "OuterTest$Sibling#sibling", "OuterTest$Inner$Deep#leaf"))
            tests.add("gradle::test::example." + id);
        return tests;
    }
    private List<String> nestedExecutions() throws Exception {
        Path file = root.resolve("build/executed.txt");
        return Files.exists(file) ? Files.readAllLines(file).stream().map(s -> "gradle::test::example." + s).sorted().toList() : List.of();
    }
    private Set<String> nestedFailures() throws Exception {
        Set<String> result = new TreeSet<>(); Path reports = root.resolve("build/test-results/test");
        if (!Files.isDirectory(reports)) return result;
        try (var files = Files.list(reports)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".xml")).toList()) {
                var cases = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file.toFile()).getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    var test = (org.w3c.dom.Element) cases.item(i);
                    if (test.getElementsByTagName("failure").getLength() + test.getElementsByTagName("error").getLength() > 0)
                        result.add("gradle::test::" + test.getAttribute("classname") + "#" + test.getAttribute("name").replace("()", ""));
                }
            }
        }
        return result;
    }
    private void clearNestedReports() throws Exception {
        Path reports = root.resolve("build/test-results/test");
        if (Files.isDirectory(reports)) try (var files = Files.walk(reports)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
    private void replaceNested(String before, String after) throws Exception {
        Path source = root.resolve("src/test/java/example/OuterTest.java");
        Files.writeString(source, Files.readString(source).replace(before, after));
    }
    private void nestedFixture(String scenario) throws Exception {
        root = Files.createDirectories(temporary.resolve("nested-workflow"));
        evidence = Files.createDirectories(root.resolve("evidence"));
        write("settings.gradle", "rootProject.name='nested-workflow'\n");
        write("build.gradle", """
                plugins { id 'java'; id 'com.sap.oss.smart-test-picker' }
                repositories { mavenCentral() }
                dependencies {
                    testImplementation 'org.junit.jupiter:junit-jupiter:5.9.3'
                    testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.9.3'
                    stpAgent files('%s')
                }
                test { useJUnitPlatform(); failFast = false }
                smartTestPicker {
                    runtimeSchemaVersion = 3
                    mappingTestTasks = [':test']
                    fullSuiteTriggers = []
                    integrationRevision = providers.systemProperty('fixture.base')
                    prBaseRevision = providers.systemProperty('fixture.base')
                    prHeadRevision = providers.systemProperty('fixture.head')
                }
                tasks.named('selectTests') {
                    if (providers.systemProperty('fixture.map').isPresent())
                        coverageMapFile.set(file(providers.systemProperty('fixture.map').get()))
                }
                """.formatted(System.getProperty("stp.test.agent.jar").replace("\\", "/").replace("'", "\\'")));
        for (String name : List.of("Other", "Tax", "Unrelated")) write("src/main/java/example/" + name + ".java",
                "package example; class " + name + " { static int " + (name.equals("Tax") ? "rate" : "value") + "() { return 1; } }\n");
        for (String name : List.of("Tax", "Unrelated")) write("src/test/java/example/" + name + "Test.java",
                "package example; import org.junit.jupiter.api.Test; import static org.junit.jupiter.api.Assertions.*; class " + name + "Test { "
                        + nestedMethod(name + "Test", name.equals("Tax") ? "direct" : "unrelated", "assertEquals(1, " + name + "." + (name.equals("Tax") ? "rate" : "value") + "());") + "}\n");
        boolean family = Set.of("setup", "deep").contains(scenario);
        write("src/test/java/example/OuterTest.java", "package example; import org.junit.jupiter.api.*; import static org.junit.jupiter.api.Assertions.*; class OuterTest {\n"
                + (family ? "@BeforeEach void setup() { int expected = 1; assertEquals(expected, Other.value()); }\n"
                        + nestedMethod("OuterTest", "direct", "assertEquals(1, Other.value());") : "")
                + "@Nested class Inner {\n" + nestedMethod("OuterTest$Inner", "nested", "assertEquals(1, Other.value());")
                + (family ? "@Nested class Deep {\n" + nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(1, Other.value());") + "}\n" : "")
                + "}\n" + (family ? "@Nested class Sibling {\n" + nestedMethod("OuterTest$Sibling", "sibling", "assertEquals(1, Other.value());") + "}\n" : "") + "}\n");
        write(".gitignore", "build/\n.gradle/\nevidence/\n");
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        git("add", "."); git("commit", "-qm", "passing baseline");
    }
    private static String nestedMethod(String type, String method, String assertion) {
        return "@Test void " + method + "() throws Exception { java.nio.file.Files.writeString(java.nio.file.Path.of(\"build/executed.txt\"), \""
                + type + "#" + method + "\\n\", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); " + assertion + " }\n";
    }

    @Test void publishedCoverageDrivesConsecutiveHeadsWithStrictCacheReuse() throws Exception {
        fixture();
        base = git("rev-parse", "HEAD");
        gradle(false, "generateGradleExecutableHeadTestInventory", "-Dstp.revision=" + base);
        Path inventory = root.resolve("build/executable-head-test-inventory.json");
        Files.copy(inventory, evidence.resolve("baseline-inventory.json"));
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        assertEquals(identities(BOTH), strings(head.runnableTests()));
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), head.runnableTests()), 2);
        Path pairs = Files.createDirectories(evidence.resolve("pairs"));
        Path fragments = Files.createDirectories(evidence.resolve("fragments"));
        Path assignments = Files.createDirectories(evidence.resolve("assignments"));
        for (var entry : plan.assignments().entrySet()) {
            String shard = entry.getKey().value();
            Path assignment = assignments.resolve("tests-" + shard + ".json");
            Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(
                    new ExecutableShardAssignment(1, plan.revision(), entry.getKey(), entry.getValue())));
            Files.copy(assignment, pairs.resolve(assignment.getFileName()));
            gradle(false, "generateSmartTestMapping", "-Dstp.revision=" + base,
                    "-Dstp.shardId=" + shard, "-Dstp.executableAssignment=" + assignment);
            Path raw = root.resolve("build/stp/executable-fragment.json");
            var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(raw));
            assertTrue(fragment.collectionCompleted());
            assertEquals(entry.getValue(), fragment.tests().keySet());
            assertTrue(fragment.unmapped().isEmpty());
            assertEdges(fragment.tests());
            Files.copy(raw, fragments.resolve("fragment-" + shard + ".json"));
            Files.copy(raw, pairs.resolve("fragment-" + shard + ".json"));
        }
        Path paired = evidence.resolve("paired-map.json.gz");
        Path separate = evidence.resolve("separate-map.json.gz");
        cli("join-fragments", "--dir", pairs.toString(), "--expected-shards", "2", "--output", paired.toString());
        cli("join-fragments", "--fragments-dir", fragments.toString(), "--assignments-dir", assignments.toString(),
                "--head-inventory", evidence.resolve("baseline-inventory.json").toString(), "--output", separate.toString());
        var codec = new ExecutableCoverageMapCodec();
        var first = codec.read(paired); var second = codec.read(separate);
        for (var map : List.of(first, second)) {
            assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState());
            assertEquals(base, map.revision().value());
            assertTrue(map.completeness().isComplete());
            assertEquals(identities(BOTH), strings(map.tests().keySet()));
            assertEdges(map.tests());
        }
        assertEquals(first.tests(), second.tests()); assertEquals(first.unmapped(), second.unmapped());
        assertEquals(first.setupScopes(), second.setupScopes()); assertEquals(first.completeness(), second.completeness());
        assertEquals(first.statistics(), second.statistics()); assertEquals(first.generator(), second.generator());
        assertEquals(first.methodCoverageReference(), second.methodCoverageReference());
        byte[] originalPaired = Files.readAllBytes(paired), originalSeparate = Files.readAllBytes(separate);
        // Mapping markers are deliberately excluded from every subsequent per-invocation count.
        clearMarkers();
        for (int revision = 1; revision <= 4; revision++) {
            Set<String> expected = switch (revision) { case 1 -> Set.of("a"); case 2 -> Set.of("b"); case 3 -> BOTH; default -> Set.of(); };
            production("a", expected.contains("a") ? "Math.abs(-1)" : "1");
            production("b", expected.contains("b") ? "Math.max(0, 1)" : "1");
            git("add", "."); git("commit", "-qm", "head " + revision);
            String current = git("rev-parse", "HEAD");
            // Normal incremental invocations cross the head boundary without forcing reruns.
            selectedRun(paired, current, expected, true, false, "stored", false);
            if (revision <= 2) {
                // Identical flags on both invocations force task bodies on an actual configuration-cache hit.
                selectedRun(paired, current, expected, true, true, "", false);
                selectedRun(paired, current, expected, true, true, "reused", false);
            }
            selectedRun(paired, current, expected, false, true, "", false);
            if (revision == 1) selectedRun(separate, current, expected, false, true, "", false);
        }
        production("a", "2");
        git("add", "."); git("commit", "-qm", "broken production A");
        String broken = git("rev-parse", "HEAD");
        clearMarkers();
        var fullFailure = gradle(true, ":module-a:test", ":module-b:test", "--rerun-tasks");
        assertTrue(fullFailure.getOutput().contains("ServiceTest"), fullFailure.getOutput());
        assertTrue(Files.readString(marker("a")).contains("works"));
        selectedRun(paired, broken, Set.of("a"), false, true, "", true);
        byte[] previousDecision = Files.readAllBytes(root.resolve("build/selected-tests.json"));
        byte[] previousReport = Files.readAllBytes(root.resolve("build/explicit-pr-selection-result.json"));
        // A failed inventory binding must invalidate the previous successful executable decision.
        var tampered = gradle(true, "selectTests", "-Dfixture.base=" + base, "-Dfixture.head=" + broken,
                "-Dfixture.map=" + paired, "-Dfixture.badInventory=true", "--no-configuration-cache", "--rerun-tasks");
        assertTrue(tampered.getOutput().contains("revision"), tampered.getOutput());
        assertFalse(Files.exists(root.resolve("build/selected-tests.json")));
        clearMarkers();
        gradle(true, "smartTest", "-Dfixture.base=" + base, "-Dfixture.head=" + broken,
                "-Dfixture.map=" + paired, "--no-configuration-cache");
        assertFalse(Files.exists(marker("a"))); assertFalse(Files.exists(marker("b")));
        Files.write(root.resolve("build/selected-tests.json"), previousDecision);
        Files.write(root.resolve("build/explicit-pr-selection-result.json"), previousReport);
        var missing = gradle(true, "selectTests", "-Dfixture.map=" + paired, "--no-configuration-cache");
        assertTrue(missing.getOutput().contains("Revision") || missing.getOutput().contains("revision"), missing.getOutput());
        assertFalse(Files.exists(root.resolve("build/selected-tests.json")));
        assertFalse(Files.exists(root.resolve("build/explicit-pr-selection-result.json")));
        gradle(true, "smartTest", "-Dfixture.base=" + base, "-Dfixture.head=" + broken,
                "-Dfixture.map=" + paired, "--no-configuration-cache");
        assertFalse(Files.exists(marker("a"))); assertFalse(Files.exists(marker("b")));
        assertArrayEquals(originalPaired, Files.readAllBytes(paired));
        assertArrayEquals(originalSeparate, Files.readAllBytes(separate));
    }

    private void selectedRun(Path map, String head, Set<String> expected, boolean cache, boolean force,
                             String cacheOutcome, boolean fails) throws Exception {
        var options = new ArrayList<>(List.of("-Dfixture.base=" + base, "-Dfixture.head=" + head,
                "-Dfixture.map=" + map, cache ? "--configuration-cache" : "--no-configuration-cache"));
        if (cache) options.add("--configuration-cache-problems=fail");
        if (force) options.addAll(List.of("--rerun-tasks", "--no-build-cache"));
        var selection = task("selectTests", false, options);
        assertCache(selection, cache, cacheOutcome);
        assertNotNull(selection.task(":generateGradleExecutableHeadTestInventory"));
        assertEquals(TaskOutcome.SUCCESS, selection.task(":generateGradleExecutableHeadTestInventory").getOutcome());
        assertDecision(root.resolve("build/selected-tests.json"), expected);
        Path cliOutput = evidence.resolve("cli-selection-" + invocation + ".json");
        cli("select-tests", "--map", map.toString(), "--project-dir", root.toString(),
                "--head-inventory", root.resolve("build/executable-head-test-inventory.json").toString(),
                "--integration-revision", base, "--pr-base-revision", base, "--pr-head-revision", head,
                "--output", cliOutput.toString());
        assertDecision(cliOutput, expected);
        clearMarkers();
        var execution = task("smartTest", fails, options);
        assertCache(execution, cache, cacheOutcome);
        for (String module : BOTH) {
            List<String> lines = Files.exists(marker(module)) ? Files.readAllLines(marker(module)) : List.of();
            assertEquals(expected.contains(module) ? List.of("works") : List.of(), lines,
                    "Exact test-body executions for " + module + " at " + head + "\n" + execution.getOutput());
        }
        System.out.println("WORKFLOW head=" + head + " cache=" + cache + " forced=" + force
                + " expected=" + identities(expected) + " failure=" + fails);
    }

    private BuildResult task(String name, boolean fails, List<String> options) throws Exception {
        var args = new ArrayList<>(List.of(name)); args.addAll(options);
        return gradle(fails, args.toArray(String[]::new));
    }
    private static void assertCache(BuildResult result, boolean enabled, String outcome) {
        if (!enabled) return;
        assertFalse(result.getOutput().contains("entry discarded"), result.getOutput());
        if (!outcome.isEmpty()) assertTrue(result.getOutput().contains("Configuration cache entry " + outcome), result.getOutput());
    }
    private void assertDecision(Path path, Set<String> expected) throws Exception {
        var json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        if (json.has("selectionOutput")) json = json.getAsJsonObject("selectionOutput");
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", json.get("status").getAsString());
        Set<String> actual = new TreeSet<>(); json.getAsJsonArray("selectedExecutableTests").forEach(v -> actual.add(v.getAsString()));
        assertEquals(identities(expected), actual);
    }
    private static void assertEdges(Map<ExecutableTestIdentity, TestCoverage> tests) {
        tests.forEach((test, coverage) -> {
            String production = test.target().targetId().contains("module-a") ? "example.ProductionA" : "example.ProductionB";
            assertEquals(Set.of(production), coverage.coveredClasses());
            assertEquals(Set.of(new MethodIdentity(production, "value", "()I")), coverage.coveredMethods());
        });
    }
    private static Set<String> identities(Set<String> modules) {
        Set<String> result = new TreeSet<>(); modules.forEach(m -> result.add("gradle::module-" + m + ":test::example.ServiceTest#works")); return result;
    }
    private static Set<String> strings(Collection<ExecutableTestIdentity> ids) {
        Set<String> result = new TreeSet<>(); ids.forEach(id -> result.add(id.toString())); return result;
    }
    private Path marker(String module) { return root.resolve("module-" + module + "/build/executed.txt"); }
    private void clearMarkers() throws Exception { for (String module : BOTH) Files.deleteIfExists(marker(module)); }
    private void production(String module, String expression) throws Exception {
        String name = "Production" + module.toUpperCase(Locale.ROOT);
        write("module-" + module + "/src/main/java/example/" + name + ".java",
                "package example; public class " + name + " { public static int value() { return " + expression + "; } }\n");
    }
    private void fixture() throws Exception {
        root = Files.createDirectories(temporary.resolve("workflow"));
        evidence = Files.createDirectories(root.resolve("evidence"));
        write("settings.gradle", "rootProject.name='workflow'; include 'module-a', 'module-b'\n");
        write("build.gradle", """
                plugins { id 'java'; id 'com.sap.oss.smart-test-picker' }
                subprojects {
                    apply plugin: 'java'
                    repositories { mavenCentral() }
                    dependencies {
                        testImplementation 'org.junit.jupiter:junit-jupiter:5.9.3'
                        testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.9.3'
                    }
                    test { useJUnitPlatform() }
                }
                dependencies { stpAgent files('%s') }
                smartTestPicker {
                    runtimeSchemaVersion = 3
                    mappingTestTasks = [':module-a:test', ':module-b:test']
                    integrationRevision = providers.systemProperty('fixture.base')
                    prBaseRevision = providers.systemProperty('fixture.base')
                    prHeadRevision = providers.systemProperty('fixture.head')
                }
                tasks.named('selectTests') {
                    if (providers.systemProperty('fixture.map').isPresent())
                        coverageMapFile.set(file(providers.systemProperty('fixture.map').get()))
                }
                if (providers.systemProperty('fixture.badInventory').getOrElse('false') == 'true') {
                    tasks.named('generateGradleExecutableHeadTestInventory') {
                        def inventoryFile = outputFile.get().asFile
                        doLast {
                            def json = new groovy.json.JsonSlurper().parse(inventoryFile)
                            json.revision = '0' * 40
                            inventoryFile.text = groovy.json.JsonOutput.toJson(json)
                        }
                    }
                }
                """.formatted(System.getProperty("stp.test.agent.jar").replace("\\", "/").replace("'", "\\'")));
        for (String module : BOTH) {
            production(module, "1");
            write("module-" + module + "/src/test/java/example/ServiceTest.java", """
                    package example;
                    public class ServiceTest {
                        @org.junit.jupiter.api.Test void works() throws Exception {
                            java.nio.file.Files.writeString(java.nio.file.Path.of("build/executed.txt"), "works\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                            org.junit.jupiter.api.Assertions.assertEquals(1, Production%s.value());
                        }
                    }
                    """.formatted(module.toUpperCase(Locale.ROOT)));
        }
        write(".gitignore", "**/build/\n.gradle/\nevidence/\n");
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        git("add", "."); git("commit", "-qm", "baseline");
    }
    private BuildResult gradle(boolean fails, String... args) throws Exception {
        var arguments = new ArrayList<>(List.of(args)); arguments.add("--stacktrace");
        var runner = GradleRunner.create().withGradleVersion("8.14").withProjectDir(root.toFile())
                .withPluginClasspath().withArguments(arguments);
        BuildResult result = fails ? runner.buildAndFail() : runner.build();
        Files.writeString(evidence.resolve("gradle-" + (++invocation) + ".log"), result.getOutput());
        System.out.println("GRADLE " + arguments + "\n" + result.getOutput());
        return result;
    }
    private void cli(String... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", Objects.requireNonNull(System.getProperty("stp.test.cli.jar"), "CLI jar test input")));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor(); Files.writeString(evidence.resolve("cli-" + (++invocation) + ".log"), text);
        System.out.println("CLI " + List.of(args) + " exit=" + exit + "\n" + text);
        assertEquals(0, exit, text);
    }
    private void write(String file, String text) throws Exception {
        Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text);
    }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
