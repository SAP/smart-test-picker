// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import static org.junit.jupiter.api.Assertions.*;
import static com.sap.oss.smarttestpicker.maven.ReactorHeadTestInventoryMojoIntegrationTest.maven;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.ExecutableTestSharder;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Publishes real collected coverage before testing the user-facing selection workflow. */
class MavenPublishedSelectionWorkflowTest {
    @TempDir Path temporary;
    private static final String VERSION = System.getProperty("smartTestPicker.version");
    private static final String PLUGIN = "com.sap.oss.smart-test-picker:smart-test-picker-maven:" + VERSION + ":";
    private static final ExecutableTestIdentity A = ExecutableTestIdentity.parse("maven:module-a::example.ServiceTest#works");
    private static final ExecutableTestIdentity B = ExecutableTestIdentity.parse("maven:module-b::example.ServiceTest#works");

    @ParameterizedTest(name = "unresolved input workflow: {0}")
    @ValueSource(strings = {"none", "tax", "helper", "resource", "tax-helper", "tax-resource", "passing-resource"})
    void unresolvedInputsCannotHideFailuresInPublishedWorkflow(String scenario) throws Exception {
        Path root = changeSafetyFixture();
        String base = git(root, "rev-parse", "HEAD");
        var all = Set.of(ExecutableTestIdentity.parse("maven:module-a::example.HelperTest#helper"),
                ExecutableTestIdentity.parse("maven:module-a::example.ResourceTest#resource"),
                ExecutableTestIdentity.parse("maven:module-b::example.TaxTest#direct"));
        Path inventory = inventory(root, base);
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        assertEquals(all, head.runnableTests());
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), all), 1);
        var entry = plan.assignments().entrySet().iterator().next();
        Path pairs = Files.createDirectories(root.resolve("target/pairs"));
        Path assignment = pairs.resolve("tests-one.json");
        Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, plan.revision(), entry.getKey(), entry.getValue())));
        var mapped = maven(root, PLUGIN + "prepare-reactor-executable-mapping", "verify", PLUGIN + "aggregate-reactor-coverage-fragment",
                "-Dfixture.mapping=true", "-DsmartTestPicker.schemaVersion=3", "-DsmartTestPicker.testsFile=" + assignment,
                "-DsmartTestPicker.revision=" + base, "-DsmartTestPicker.shardId=" + entry.getKey().value(),
                "-DsmartTestPicker.fragmentOutput=" + pairs.resolve("fragment-one.json"),
                "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/evidence.json"));
        assertEquals(0, mapped.exitCode(), mapped.output());
        Path map = root.resolve("target/test-coverage-map.json");
        assertCli(root, "join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", map.toString());
        var publication = new ExecutableCoverageMapCodec().read(map);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, publication.lifecycleState());
        assertTrue(publication.completeness().isComplete());
        assertEquals(all, publication.tests().keySet());
        assertTrue(publication.unmapped().isEmpty());
        assertTrue(publication.tests().values().stream().allMatch(c -> c.outcome() == TestOutcome.PASS
                && c.collectionStatus() == CollectionStatus.COLLECTED_WITH_COVERAGE));
        byte[] original = Files.readAllBytes(map);

        if (scenario.equals("passing-resource")) {
            write(root, "module-b/src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
            String seed = commit(root, "seed precise selection");
            clearSafetyOutputs(root);
            var selected = maven(root, "test-compile", PLUGIN + "smart-test", "-DsmartTestPicker.integrationRevision=" + base,
                    "-DsmartTestPicker.prBaseRevision=" + base, "-DsmartTestPicker.prHeadRevision=" + seed);
            assertEquals(0, selected.exitCode(), selected.output());
            assertEquals(List.of("maven:module-b::example.TaxTest#direct"), safetyExecutions(root));
            assertEquals("SELECTED", read(root.resolve("target/selected-tests.json")).get("status").getAsString());
            git(root, "checkout", "--detach", base);
        }
        if (scenario.startsWith("tax"))
            write(root, "module-b/src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
        boolean helper = scenario.contains("helper"), resource = scenario.contains("resource");
        boolean failing = helper || (resource && !scenario.equals("passing-resource"));
        String path = helper ? "module-a/src/test/java/example/Data.java" : "module-a/src/main/resources/price.txt";
        if (helper) write(root, path, "package example; class Data { static int value() { return 2; } }\n");
        if (resource) write(root, path, failing ? "2\n" : " 1\n");
        git(root, "add", "."); git(root, "commit", "--allow-empty", "-qm", "independent head " + scenario);
        String revision = git(root, "rev-parse", "HEAD");
        clearSafetyOutputs(root);
        var full = maven(root, "--fail-at-end", "test");
        assertEquals(failing, full.exitCode() != 0, full.output());
        assertEquals(all.stream().map(Object::toString).sorted().toList(), safetyExecutions(root));
        Set<String> failures = nestedFailures(root);
        assertEquals(failing ? Set.of("maven:module-a::example." + (helper ? "HelperTest#helper" : "ResourceTest#resource")) : Set.of(), failures);
        if (failing) assertTrue(full.output().contains("expected: <1> but was: <2>"), full.output());
        assertEquals(resource && failing ? "2" : "1", Files.readString(root.resolve("module-a/target/classes/price.txt")).trim());
        assertEquals(all, new ExecutableHeadTestInventoryCodec().read(inventory(root, revision).toFile()).runnableTests());
        Path cli = root.resolve("target/cli-selection.json");
        assertCli(root, "select-tests", "--map", map.toString(), "--project-dir", root.toString(), "--head-inventory", inventory.toString(),
                "--integration-revision", base, "--pr-base-revision", base, "--pr-head-revision", revision, "--output", cli.toString());
        clearSafetyOutputs(root);
        var selected = maven(root, "test-compile", PLUGIN + "smart-test", "-DsmartTestPicker.integrationRevision=" + base,
                "-DsmartTestPicker.prBaseRevision=" + base, "-DsmartTestPicker.prHeadRevision=" + revision);
        var decision = read(root.resolve("target/selected-tests.json"));
        var executions = safetyExecutions(root);
        System.out.println("CHANGE-SAFETY " + scenario + " fullExit=" + full.exitCode() + " selectedExit=" + selected.exitCode()
                + " decision=" + decision + " executions=" + executions + " fullFailures=" + failures + " selectedFailures=" + nestedFailures(root));
        assertArrayEquals(original, Files.readAllBytes(map));
        assertEquals(resource && failing ? "2" : "1", Files.readString(root.resolve("module-a/target/classes/price.txt")).trim());
        String expected = helper || resource ? "FULL_SUITE" : scenario.equals("tax") ? "SELECTED" : "NONE";
        assertAll(
                () -> assertEquals(expected, decision.get("status").getAsString()),
                () -> assertEquals(expected, read(cli).getAsJsonObject("selectionOutput").get("status").getAsString()),
                () -> assertEquals(failing, selected.exitCode() != 0, selected.output()),
                () -> assertEquals(failures, nestedFailures(root)),
                () -> { if (helper || resource) assertTrue(decision.get("reason").getAsString().contains(path), decision.toString()); },
                () -> { if (failing) assertTrue(selected.output().contains("expected: <1> but was: <2>"), selected.output()); }
        );
        if (failing) {
            assertTrue(executions.containsAll(failures));
            assertEquals(executions.size(), new HashSet<>(executions).size());
        } else {
            assertEquals(scenario.equals("passing-resource") ? all.stream().map(Object::toString).sorted().toList()
                    : scenario.equals("tax") ? List.of("maven:module-b::example.TaxTest#direct") : List.of(), executions);
        }
    }

    private Path changeSafetyFixture() throws Exception {
        Path root = fixture();
        for (String module : List.of("a", "b")) {
            Files.delete(root.resolve("module-" + module + "/src/test/java/example/ServiceTest.java"));
            Files.delete(root.resolve("module-" + module + "/src/main/java/example/Production" + module.toUpperCase(Locale.ROOT) + ".java"));
        }
        write(root, "module-a/src/main/java/example/Price.java", """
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
        write(root, "module-b/src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return 1; } }\n");
        write(root, "module-a/src/test/java/example/Data.java", "package example; class Data { static int value() { return 1; } }\n");
        write(root, "module-a/src/main/resources/price.txt", "1\n");
        for (String type : List.of("HelperTest", "ResourceTest", "TaxTest")) {
            String method = type.equals("HelperTest") ? "helper" : type.equals("ResourceTest") ? "resource" : "direct";
            String call = type.equals("HelperTest") ? "Price.identity(Data.value())" : type.equals("ResourceTest") ? "Price.read()" : "Tax.rate()";
            write(root, "module-" + (type.equals("TaxTest") ? "b" : "a") + "/src/test/java/example/" + type + ".java",
                    "package example; import org.junit.jupiter.api.Test; import static org.junit.jupiter.api.Assertions.*; class " + type + " { "
                            + nestedMethod(type, method, "assertEquals(1, " + call + ");") + "}\n");
        }
        commit(root, "passing change-safety baseline");
        return root;
    }

    private static List<String> safetyExecutions(Path root) throws Exception {
        var result = new ArrayList<String>();
        for (String module : List.of("a", "b")) {
            Path marker = root.resolve("module-" + module + "/target/executed.txt");
            if (Files.exists(marker)) for (String line : Files.readAllLines(marker)) result.add("maven:module-" + module + "::example." + line);
        }
        return result.stream().sorted().toList();
    }

    private static void clearSafetyOutputs(Path root) throws Exception {
        for (String module : List.of("a", "b")) {
            Path directory = root.resolve("module-" + module + "/target");
            if (Files.isDirectory(directory)) try (var files = Files.walk(directory)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    @ParameterizedTest(name = "nested source workflow: {0}")
    @ValueSource(strings = {"unchanged", "tax", "nested", "mixed", "setup", "deep"})
    void nestedSourceChangesExecuteExactlyThePublishedSelection(String scenario) throws Exception {
        Path root = nestedFixture(scenario);
        String base = git(root, "rev-parse", "HEAD");
        Path inventory = inventory(root, base);
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        Set<ExecutableTestIdentity> all = nestedIdentities(scenario, true);
        assertEquals(all, head.runnableTests());
        Path pairs = Files.createDirectories(root.resolve("target/pairs"));
        Path assignment = pairs.resolve("tests-one.json");
        Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, new CoverageMapRevision(base), new ShardId("one"), head.runnableTests())));
        Path raw = pairs.resolve("fragment-one.json");
        var mapping = maven(root, PLUGIN + "prepare-reactor-executable-mapping", "verify", PLUGIN + "aggregate-reactor-coverage-fragment",
                "-Dfixture.mapping=true", "-DsmartTestPicker.schemaVersion=3", "-DsmartTestPicker.testsFile=" + assignment,
                "-DsmartTestPicker.revision=" + base, "-DsmartTestPicker.shardId=one", "-DsmartTestPicker.fragmentOutput=" + raw,
                "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/evidence.json"));
        assertEquals(0, mapping.exitCode(), mapping.output());
        var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(raw));
        assertEquals(all, fragment.tests().keySet()); assertTrue(fragment.unmapped().isEmpty()); assertTrue(fragment.collectionCompleted());
        assertTrue(fragment.tests().get(ExecutableTestIdentity.parse("maven:module-a::example.OuterTest$Inner#nested"))
                .coveredClasses().contains("example.Other"));
        Path map = root.resolve("target/test-coverage-map.json");
        assertCli(root, "join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", map.toString());
        byte[] published = Files.readAllBytes(map);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, new ExecutableCoverageMapCodec().read(map).lifecycleState());
        if (scenario.equals("tax") || scenario.equals("mixed"))
            write(root, "module-a/src/main/java/example/Tax.java", "package example; class Tax { static int rate() { return Math.abs(-1); } }\n");
        if (scenario.equals("nested") || scenario.equals("mixed")) replaceNested(root, "assertEquals(1, Other.value())", "assertEquals(2, Other.value())");
        if (scenario.equals("setup")) replaceNested(root, "int expected = 1", "int expected = Math.abs(-1)");
        if (scenario.equals("deep")) replaceNested(root, nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(1, Other.value());"),
                nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(2, Other.value());"));
        git(root, "add", "."); git(root, "commit", "--allow-empty", "-qm", "head " + scenario);
        String current = git(root, "rev-parse", "HEAD");
        boolean failing = Set.of("nested", "mixed", "deep").contains(scenario);
        clearMarkers(root);
        var full = maven(root, "test");
        assertEquals(failing, full.exitCode() != 0, full.output());
        assertEquals(all.stream().map(Object::toString).sorted().toList(), nestedExecutions(root));
        Set<String> failures = nestedFailures(root);
        Set<String> expectedFailures = failing ? Set.of("maven:module-a::example.OuterTest$Inner#nested") : Set.of();
        if (scenario.equals("deep")) expectedFailures = Set.of("maven:module-a::example.OuterTest$Inner$Deep#leaf");
        assertEquals(expectedFailures, failures);
        inventory(root, current);
        Path cliResult = root.resolve("target/cli-selection.json");
        assertCli(root, "select-tests", "--map", map.toString(), "--project-dir", root.toString(),
                "--head-inventory", inventory.toString(), "--integration-revision", base,
                "--pr-base-revision", base, "--pr-head-revision", current, "--output", cliResult.toString());
        Set<ExecutableTestIdentity> expected = nestedIdentities(scenario, false);
        System.out.println("NESTED " + scenario + " decision=" + read(cliResult) + " fullFailures=" + failures);
        assertSelection(read(cliResult).getAsJsonObject("selectionOutput"), expected);
        clearMarkers(root);
        Path reports = root.resolve("module-a/target/surefire-reports");
        if (Files.isDirectory(reports)) try (var files = Files.walk(reports)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
        var selected = maven(root, "test-compile", PLUGIN + "smart-test", "-DsmartTestPicker.integrationRevision=" + base,
                "-DsmartTestPicker.prBaseRevision=" + base, "-DsmartTestPicker.prHeadRevision=" + current);
        assertEquals(failing, selected.exitCode() != 0, selected.output());
        assertSelection(read(root.resolve("target/selected-tests.json")), expected);
        assertEquals(expected.stream().map(Object::toString).sorted().toList(), nestedExecutions(root));
        assertEquals(failures, nestedFailures(root), "Selected execution must expose the same failures as the full suite");
        assertArrayEquals(published, Files.readAllBytes(map));
    }

    private static Set<ExecutableTestIdentity> nestedIdentities(String scenario, boolean all) {
        Set<String> tests = new TreeSet<>();
        if (all || Set.of("tax", "mixed").contains(scenario)) tests.add("TaxTest#direct");
        if (all) tests.add("UnrelatedTest#unrelated");
        if (all || Set.of("nested", "mixed", "setup", "deep").contains(scenario)) tests.add("OuterTest$Inner#nested");
        if (Set.of("setup", "deep").contains(scenario)) tests.addAll(List.of("OuterTest#direct", "OuterTest$Sibling#sibling", "OuterTest$Inner$Deep#leaf"));
        Set<ExecutableTestIdentity> result = new TreeSet<>();
        tests.forEach(test -> result.add(ExecutableTestIdentity.parse("maven:module-a::example." + test)));
        return result;
    }
    private static List<String> nestedExecutions(Path root) throws Exception {
        Path file = root.resolve("module-a/target/executed.txt");
        return Files.exists(file) ? Files.readAllLines(file).stream().map(s -> "maven:module-a::example." + s).sorted().toList() : List.of();
    }
    private static Set<String> nestedFailures(Path root) throws Exception {
        Set<String> result = new TreeSet<>(); Path reports = root.resolve("module-a/target/surefire-reports");
        if (!Files.isDirectory(reports)) return result;
        try (var files = Files.list(reports)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".xml")).toList()) {
                var cases = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file.toFile()).getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    var test = (org.w3c.dom.Element) cases.item(i);
                    if (test.getElementsByTagName("failure").getLength() + test.getElementsByTagName("error").getLength() > 0)
                        result.add("maven:module-a::" + test.getAttribute("classname") + "#" + test.getAttribute("name"));
                }
            }
        }
        return result;
    }
    private static void replaceNested(Path root, String before, String after) throws Exception {
        Path file = root.resolve("module-a/src/test/java/example/OuterTest.java");
        Files.writeString(file, Files.readString(file).replace(before, after));
    }
    private Path nestedFixture(String scenario) throws Exception {
        Path root = fixture();
        Path pom = root.resolve("pom.xml");
        Files.writeString(pom, Files.readString(pom).replace("<module>module-b</module>", ""));
        Files.delete(root.resolve("module-a/src/test/java/example/ServiceTest.java"));
        for (String name : List.of("Other", "Tax", "Unrelated")) write(root, "module-a/src/main/java/example/" + name + ".java",
                "package example; class " + name + " { static int " + (name.equals("Tax") ? "rate" : "value") + "() { return 1; } }\n");
        for (String name : List.of("Tax", "Unrelated")) write(root, "module-a/src/test/java/example/" + name + "Test.java",
                "package example; import org.junit.jupiter.api.Test; import static org.junit.jupiter.api.Assertions.*; class " + name + "Test { "
                        + nestedMethod(name + "Test", name.equals("Tax") ? "direct" : "unrelated", "assertEquals(1, " + name + "." + (name.equals("Tax") ? "rate" : "value") + "());") + "}\n");
        boolean family = Set.of("setup", "deep").contains(scenario);
        write(root, "module-a/src/test/java/example/OuterTest.java", "package example; import org.junit.jupiter.api.*; import static org.junit.jupiter.api.Assertions.*; class OuterTest {\n"
                + (family ? "@BeforeEach void setup() { int expected = 1; assertEquals(expected, Other.value()); }\n"
                        + nestedMethod("OuterTest", "direct", "assertEquals(1, Other.value());") : "")
                + "@Nested class Inner {\n" + nestedMethod("OuterTest$Inner", "nested", "assertEquals(1, Other.value());")
                + (family ? "@Nested class Deep {\n" + nestedMethod("OuterTest$Inner$Deep", "leaf", "assertEquals(1, Other.value());") + "}\n" : "")
                + "}\n" + (family ? "@Nested class Sibling {\n" + nestedMethod("OuterTest$Sibling", "sibling", "assertEquals(1, Other.value());") + "}\n" : "") + "}\n");
        commit(root, "passing nested baseline"); return root;
    }
    private static String nestedMethod(String type, String method, String assertion) {
        return "@Test void " + method + "() throws Exception { java.nio.file.Files.writeString(java.nio.file.Path.of(\"target/executed.txt\"), \""
                + type + "#" + method + "\\n\", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); " + assertion + " }\n";
    }

    @Test
    void staleIntegrationFailsWithoutExecutingPreviousSelection() throws Exception {
        Path root = fixture();
        String base = git(root, "rev-parse", "HEAD");
        var head = new ExecutableHeadTestInventoryCodec().read(inventory(root, base).toFile());
        assertEquals(Set.of(A, B), head.runnableTests());
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), head.runnableTests()), 2);
        Path pairs = Files.createDirectories(root.resolve("target/pairs"));
        for (var entry : plan.assignments().entrySet()) {
            String shard = entry.getKey().value();
            Path assignment = pairs.resolve("tests-" + shard + ".json");
            Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                    1, plan.revision(), entry.getKey(), entry.getValue())));
            Path fragment = pairs.resolve("fragment-" + shard + ".json");
            var collected = maven(root, PLUGIN + "prepare-reactor-executable-mapping", "verify",
                    PLUGIN + "aggregate-reactor-coverage-fragment", "-Dfixture.mapping=true",
                    "-DsmartTestPicker.schemaVersion=3", "-DsmartTestPicker.testsFile=" + assignment,
                    "-DsmartTestPicker.revision=" + base, "-DsmartTestPicker.shardId=" + shard,
                    "-DsmartTestPicker.fragmentOutput=" + fragment,
                    "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/evidence-" + shard + ".json"));
            assertEquals(0, collected.exitCode(), collected.output());
            var decoded = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragment));
            assertTrue(decoded.collectionCompleted());
            assertEquals(entry.getValue(), decoded.tests().keySet());
            assertTrue(decoded.unmapped().isEmpty());
            assertEdges(decoded.tests());
        }
        Path mapFile = root.resolve("target/test-coverage-map.json");
        assertCli(root, "join-fragments", "--dir", pairs.toString(), "--expected-shards", "2", "--output", mapFile.toString());
        var published = new ExecutableCoverageMapCodec().read(mapFile);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, published.lifecycleState());
        assertTrue(published.completeness().isComplete());
        assertEquals(Set.of(A, B), published.tests().keySet());
        byte[] publishedBytes = Files.readAllBytes(mapFile);

        source(root, "A", "Math.abs(-1)");
        String prHead = commit(root, "change production A");
        clearExecutionResults(root);
        var selected = maven(root, "test-compile", PLUGIN + "smart-test",
                "-DsmartTestPicker.integrationRevision=" + base, "-DsmartTestPicker.prBaseRevision=" + base,
                "-DsmartTestPicker.prHeadRevision=" + prHead);
        assertEquals(0, selected.exitCode(), selected.output());
        Path decision = root.resolve("target/selected-tests.json");
        Path report = root.resolve("target/explicit-pr-selection-result.json");
        assertSelection(read(decision), Set.of(A));
        assertExecuted(root, Set.of(A));
        byte[] previousReport = Files.readAllBytes(report);
        for (String module : List.of("a", "b"))
            assertTrue(Files.isRegularFile(root.resolve("module-" + module + "/target/stp/selected-surefire-default-test.includes")));
        assertArrayEquals(publishedBytes, Files.readAllBytes(mapFile));

        git(root, "checkout", "-b", "integration", base);
        write(root, "integration.txt", "Independent integration change\n");
        String integration = commit(root, "advance integration independently");
        git(root, "checkout", "--detach", prHead);
        assertEquals(base, git(root, "merge-base", base, integration));
        assertEquals(base, git(root, "merge-base", base, prHead));
        assertEquals(base, git(root, "merge-base", integration, prHead));
        clearExecutionResults(root);
        var blocked = maven(root, "test-compile", PLUGIN + "smart-test",
                "-DsmartTestPicker.integrationRevision=" + integration, "-DsmartTestPicker.prBaseRevision=" + base,
                "-DsmartTestPicker.prHeadRevision=" + prHead);
        String reason = "BASE_OUT_OF_DATE: integration revision is not an ancestor of PR head revision";
        assertEquals("BASE_OUT_OF_DATE", read(report).get("status").getAsString());
        assertEquals(reason, read(report).get("reason").getAsString());
        assertFalse(Arrays.equals(previousReport, Files.readAllBytes(report)), "The blocked decision must replace the prior successful report");
        assertFalse(Files.exists(decision), "A blocked run must not leave a runnable selection");
        for (String module : List.of("a", "b")) {
            assertFalse(Files.exists(root.resolve("module-" + module + "/target/stp/selected-surefire-default-test.includes")));
            assertFalse(Files.exists(root.resolve("module-" + module + "/target/surefire-reports")));
        }
        assertExecuted(root, Set.of());
        assertArrayEquals(publishedBytes, Files.readAllBytes(mapFile));
        System.out.println("Stale integration: outer exit=" + blocked.exitCode() + ", status=BASE_OUT_OF_DATE, executions=[]");
        assertNotEquals(0, blocked.exitCode(), blocked.output());
        assertTrue(blocked.output().contains(reason), blocked.output());
        assertTrue(blocked.output().contains("Update the PR with integration revision " + integration), blocked.output());
        assertTrue(blocked.output().contains("rerun"), blocked.output());

        for (String control : List.of("selected", "none", "full-suite")) {
            String revision = control.equals("none") ? base : prHead;
            git(root, "checkout", "--detach", revision);
            clearExecutionResults(root);
            var result = maven(root, "test-compile", PLUGIN + "smart-test",
                    "-DsmartTestPicker.integrationRevision=" + base, "-DsmartTestPicker.prBaseRevision=" + base,
                    "-DsmartTestPicker.prHeadRevision=" + revision,
                    "-DsmartTestPicker.maxCommitDistance=" + (control.equals("full-suite") ? "0" : "500"));
            assertEquals(0, result.exitCode(), result.output());
            Set<ExecutableTestIdentity> expected = control.equals("none") ? Set.of()
                    : control.equals("full-suite") ? Set.of(A, B) : Set.of(A);
            if (control.equals("full-suite")) assertEquals("FULL_SUITE", read(decision).get("status").getAsString());
            else assertSelection(read(decision), expected);
            assertExecuted(root, expected);
            assertArrayEquals(publishedBytes, Files.readAllBytes(mapFile));
            System.out.println("After blocked run: " + control + ", outer exit=" + result.exitCode() + ", executed=" + expected);
        }
    }

    private static void clearExecutionResults(Path root) throws Exception {
        clearMarkers(root);
        for (String module : List.of("a", "b")) {
            Path reports = root.resolve("module-" + module + "/target/surefire-reports");
            if (Files.isDirectory(reports)) try (var files = Files.walk(reports)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    @ParameterizedTest(name = "published workflow: paired={0}")
    @ValueSource(booleans = {true, false})
    void collectedPublishedMapDrivesActualExecutionAcrossHeads(boolean paired) throws Exception {
        Path root = fixture();
        String base = git(root, "rev-parse", "HEAD");
        Path inventory = inventory(root, base);
        var head = new ExecutableHeadTestInventoryCodec().read(inventory.toFile());
        assertEquals(Set.of(A, B), head.runnableTests());
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), head.runnableTests()), 2);
        Path pairs = Files.createDirectories(root.resolve("target/pairs"));
        Path assignments = Files.createDirectories(root.resolve("target/assignments"));
        Path fragments = Files.createDirectories(root.resolve("target/fragments"));
        Map<Path, byte[]> raw = new LinkedHashMap<>();
        for (var entry : plan.assignments().entrySet()) {
            String shard = entry.getKey().value();
            Path assignment = pairs.resolve("tests-" + shard + ".json");
            Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                    1, plan.revision(), entry.getKey(), entry.getValue())));
            Path fragment = pairs.resolve("fragment-" + shard + ".json");
            var collected = maven(root, PLUGIN + "prepare-reactor-executable-mapping", "verify",
                    PLUGIN + "aggregate-reactor-coverage-fragment", "-Dfixture.mapping=true",
                    "-DsmartTestPicker.schemaVersion=3", "-DsmartTestPicker.testsFile=" + assignment,
                    "-DsmartTestPicker.revision=" + base, "-DsmartTestPicker.shardId=" + shard,
                    "-DsmartTestPicker.fragmentOutput=" + fragment,
                    "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/evidence-" + shard + ".json"));
            assertEquals(0, collected.exitCode(), collected.output());
            var decoded = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragment));
            assertTrue(decoded.collectionCompleted());
            assertEquals(entry.getValue(), decoded.tests().keySet());
            assertTrue(decoded.unmapped().isEmpty());
            assertEdges(decoded.tests());
            raw.put(fragment, Files.readAllBytes(fragment));
            Files.copy(assignment, assignments.resolve(assignment.getFileName()));
            Files.copy(fragment, fragments.resolve(fragment.getFileName()));
        }
        Path mapFile = root.resolve("target/test-coverage-map.json");
        Path other = root.resolve("target/other-map.json.gz");
        publish(root, pairs, assignments, fragments, inventory, paired, mapFile);
        publish(root, pairs, assignments, fragments, inventory, !paired, other);
        var codec = new ExecutableCoverageMapCodec();
        var published = codec.read(mapFile);
        var second = codec.read(other);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, published.lifecycleState());
        assertEquals(new CoverageMapRevision(base), published.revision());
        assertTrue(published.completeness().isComplete());
        assertEquals(Set.of(A, B), published.tests().keySet());
        assertEdges(published.tests());
        assertEquals(published.tests(), second.tests());
        assertEquals(published.unmapped(), second.unmapped());
        assertEquals(published.setupScopes(), second.setupScopes());
        assertEquals(published.completeness(), second.completeness());
        assertEquals(published.statistics(), second.statistics());
        assertEquals(published.schemaVersion(), second.schemaVersion());
        assertEquals(published.revision(), second.revision());
        assertEquals(published.lifecycleState(), second.lifecycleState());
        assertEquals(published.generator(), second.generator());
        assertEquals(published.methodCoverageReference(), second.methodCoverageReference());
        byte[] publishedBytes = Files.readAllBytes(mapFile);

        List<Set<ExecutableTestIdentity>> decisions = List.of(Set.of(A), Set.of(B), Set.of(A, B), Set.of());
        for (int index = 0; index < decisions.size(); index++) {
            Set<ExecutableTestIdentity> expected = decisions.get(index);
            source(root, "A", expected.contains(A) ? "Math.abs(-1)" : "1");
            source(root, "B", expected.contains(B) ? "Math.abs(-1)" : "1");
            String revision = commit(root, "head " + (index + 1));
            Path currentInventory = inventory(root, revision);
            Path cliDecision = root.resolve("target/cli-selection.json");
            assertCli(root, "select-tests", "--map", mapFile.toString(), "--project-dir", root.toString(),
                    "--head-inventory", currentInventory.toString(), "--integration-revision", base,
                    "--pr-base-revision", base, "--pr-head-revision", revision, "--output", cliDecision.toString());
            assertSelection(read(cliDecision).getAsJsonObject("selectionOutput"), expected);
            clearMarkers(root);
            var selected = maven(root, "test-compile", PLUGIN + "smart-test",
                    "-DsmartTestPicker.integrationRevision=" + base, "-DsmartTestPicker.prBaseRevision=" + base,
                    "-DsmartTestPicker.prHeadRevision=" + revision);
            assertEquals(0, selected.exitCode(), selected.output());
            assertSelection(read(root.resolve("target/selected-tests.json")), expected);
            assertExecuted(root, expected);
            assertArrayEquals(publishedBytes, Files.readAllBytes(mapFile), "Selection must consume the original published file");
            System.out.println("Maven published workflow paired=" + paired + " H" + (index + 1) + " executed=" + expected);
        }

        source(root, "A", "2");
        String failingHead = commit(root, "failing production change");
        inventory(root, failingHead);
        clearMarkers(root);
        var ordinary = maven(root, "test");
        assertNotEquals(0, ordinary.exitCode(), ordinary.output());
        assertTrue(ordinary.output().contains("ServiceTest"), ordinary.output());
        assertExecuted(root, Set.of(A));
        clearMarkers(root);
        var failure = maven(root, "test-compile", PLUGIN + "smart-test",
                "-DsmartTestPicker.integrationRevision=" + base, "-DsmartTestPicker.prBaseRevision=" + base,
                "-DsmartTestPicker.prHeadRevision=" + failingHead);
        assertNotEquals(0, failure.exitCode(), failure.output());
        assertSelection(read(root.resolve("target/selected-tests.json")), Set.of(A));
        assertExecuted(root, Set.of(A));
        byte[] previousDecision = Files.readAllBytes(root.resolve("target/selected-tests.json"));
        byte[] previousReport = Files.readAllBytes(root.resolve("target/explicit-pr-selection-result.json"));
        for (String goal : List.of("select-tests", "root-select-tests", "smart-test")) {
            Files.write(root.resolve("target/selected-tests.json"), previousDecision);
            Files.write(root.resolve("target/explicit-pr-selection-result.json"), previousReport);
            clearMarkers(root);
            var invalid = maven(root, PLUGIN + goal);
            assertNotEquals(0, invalid.exitCode(), invalid.output());
            assertTrue(invalid.output().contains("integrationRevision") && invalid.output().contains("prHeadRevision"), invalid.output());
            assertFalse(Files.exists(root.resolve("target/selected-tests.json")), goal);
            assertFalse(Files.exists(root.resolve("target/explicit-pr-selection-result.json")), goal);
            assertExecuted(root, Set.of());
        }
        for (var entry : raw.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
    }

    private static void assertEdges(Map<ExecutableTestIdentity, TestCoverage> tests) {
        tests.forEach((identity, coverage) -> {
            String production = identity.equals(A) ? "example.ProductionA" : "example.ProductionB";
            assertEquals(Set.of(production), coverage.coveredClasses());
            assertEquals(Set.of(new MethodIdentity(production, "value", "()I")), coverage.coveredMethods());
        });
    }

    private static void publish(Path root, Path pairs, Path assignments, Path fragments, Path inventory,
                                boolean paired, Path output) throws Exception {
        if (paired) assertCli(root, "join-fragments", "--dir", pairs.toString(), "--expected-shards", "2", "--output", output.toString());
        else assertCli(root, "join-fragments", "--fragments-dir", fragments.toString(), "--assignments-dir", assignments.toString(),
                "--head-inventory", inventory.toString(), "--output", output.toString());
    }

    private static Path inventory(Path root, String revision) throws Exception {
        var result = maven(root, "process-test-classes", PLUGIN + "generate-reactor-head-test-inventory",
                "-DsmartTestPicker.schemaVersion=3", "-DsmartTestPicker.prHeadRevision=" + revision);
        assertEquals(0, result.exitCode(), result.output());
        return root.resolve(".stp/head-test-inventory.json");
    }

    private static void assertCli(Path root, String... arguments) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("stp.test.cli.jar")));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text);
    }

    private static void assertSelection(JsonObject selection, Set<ExecutableTestIdentity> expected) {
        assertNotNull(selection);
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", selection.get("status").getAsString());
        Set<String> actual = new TreeSet<>();
        selection.getAsJsonArray("selectedExecutableTests").forEach(value -> actual.add(value.getAsString()));
        assertEquals(expected.stream().map(Object::toString).collect(java.util.stream.Collectors.toSet()), actual);
    }

    private static JsonObject read(Path file) throws Exception { return JsonParser.parseString(Files.readString(file)).getAsJsonObject(); }
    private static void clearMarkers(Path root) throws Exception {
        for (String module : List.of("a", "b")) Files.deleteIfExists(root.resolve("module-" + module + "/target/executed.txt"));
    }
    private static void assertExecuted(Path root, Set<ExecutableTestIdentity> expected) throws Exception {
        var actual = new ArrayList<String>();
        for (String module : List.of("a", "b")) {
            Path marker = root.resolve("module-" + module + "/target/executed.txt");
            if (Files.exists(marker)) for (String method : Files.readAllLines(marker)) actual.add("maven:module-" + module + "::example.ServiceTest#" + method);
        }
        assertEquals(expected.stream().map(Object::toString).sorted().toList(), actual.stream().sorted().toList(), "Each selected occurrence must run exactly once");
    }
    private static void source(Path root, String suffix, String expression) throws Exception {
        write(root, "module-" + suffix.toLowerCase(Locale.ROOT) + "/src/main/java/example/Production" + suffix + ".java",
                "package example; public class Production" + suffix + " { public static int value() { return " + expression + "; } }\n");
    }
    private Path fixture() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("reactor"));
        write(root, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                <groupId>example</groupId><artifactId>workflow</artifactId><version>1</version><packaging>pom</packaging>
                <modules><module>module-a</module><module>module-b</module></modules>
                <properties><maven.compiler.release>17</maven.compiler.release></properties>
                <dependencies><dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.9.3</version><scope>test</scope></dependency></dependencies>
                <build><plugins><plugin><artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version></plugin>
                <plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version></plugin>
                <plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId><version>%s</version></plugin>
                </plugins></build>
                <profiles><profile><id>mapping</id><activation><property><name>fixture.mapping</name></property></activation>
                <build><plugins><plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId>
                <configuration><moduleFragmentOutput>${smartTestPicker.moduleFragmentOutput}</moduleFragmentOutput><moduleEvidenceOutput>${smartTestPicker.moduleEvidenceOutput}</moduleEvidenceOutput></configuration>
                <executions><execution><id>fragment</id><phase>verify</phase><goals><goal>generate-coverage-fragment</goal></goals></execution></executions>
                </plugin></plugins></build></profile></profiles></project>
                """.formatted(VERSION));
        for (String module : List.of("a", "b")) {
            write(root, "module-" + module + "/pom.xml", """
                    <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                    <parent><groupId>example</groupId><artifactId>workflow</artifactId><version>1</version></parent>
                    <artifactId>module-%s</artifactId></project>
                    """.formatted(module));
            source(root, module.toUpperCase(Locale.ROOT), "1");
            write(root, "module-" + module + "/src/test/java/example/ServiceTest.java", """
                    package example;
                    public class ServiceTest {
                        @org.junit.jupiter.api.Test void works() throws Exception {
                            java.nio.file.Files.writeString(java.nio.file.Path.of("target/executed.txt"), "works\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                            org.junit.jupiter.api.Assertions.assertEquals(1, Production%s.value());
                        }
                    }
                    """.formatted(module.toUpperCase(Locale.ROOT)));
        }
        write(root, ".gitignore", "**/target/\n.stp/\nfunctional-test-settings.xml\n");
        git(root, "init", "-q"); git(root, "config", "user.name", "Test"); git(root, "config", "user.email", "test@example.invalid");
        git(root, "config", "commit.gpgsign", "false"); git(root, "config", "tag.gpgsign", "false");
        commit(root, "baseline");
        return root;
    }
    private static String commit(Path root, String subject) throws Exception {
        git(root, "add", "."); git(root, "commit", "-qm", subject); return git(root, "rev-parse", "HEAD");
    }
    private static void write(Path root, String file, String text) throws Exception {
        Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text);
    }
    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
