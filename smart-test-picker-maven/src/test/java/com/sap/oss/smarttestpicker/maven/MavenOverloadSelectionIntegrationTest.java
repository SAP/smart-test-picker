// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.ExecutableTestSharder;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Published real coverage must yield an executable, signature-preserving overload plan. */
class MavenOverloadSelectionIntegrationTest {
    @TempDir Path root;
    private static final String TARGET = "maven:.";
    private static final String INT = TARGET + "::example.OverloadTest#check(int)";
    private static final String STRING = TARGET + "::example.OverloadTest#check(java.lang.String)";
    private static final String OTHER = TARGET + "::example.OverloadTest#unrelated";
    private static final Set<String> PAIR = Set.of(INT, STRING);
    private static final Set<String> ALL = Set.of(INT, STRING, OTHER);
    private int invocation;
    private String collector;
    private record Run(int exit, String output) {}

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void realPublishedCoverageSelectsAndExecutesCompleteOverloads(String value) throws Exception {
        collector = value; fixture();
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        git("add", "."); git("commit", "-qm", "passing baseline");
        String base = git("rev-parse", "HEAD");
        discover(base);
        var inventory = new ExecutableHeadTestInventoryCodec().read(inventoryPath().toFile());
        assertEquals(ALL, strings(inventory.runnableTests()), "Declared signatures from actual discovery");
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision(base), inventory.runnableTests()), 1);
        var entry = plan.assignments().entrySet().iterator().next();
        Path pairs = Files.createDirectories(root.resolve("evidence/pairs"));
        Path assignment = pairs.resolve("tests-0.json");
        Files.write(assignment, new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, plan.revision(), entry.getKey(), entry.getValue())));
        mapping(base, assignment);
        Files.copy(fragmentPath(), pairs.resolve("fragment-0.json"));
        cli("join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", mapPath().toString());
        var map = new ExecutableCoverageMapCodec().read(mapPath());
        assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState());
        assertTrue(map.completeness().isComplete()); assertTrue(map.unmapped().isEmpty());
        assertEquals(ALL, strings(map.tests().keySet()));
        for (String id : ALL) {
            String type = id.equals(INT) ? "A" : id.equals(STRING) ? "B" : "C";
            var coverage = map.tests().get(ExecutableTestIdentity.parse(id));
            assertEquals(Set.of("example.Production" + type), coverage.coveredClasses());
            assertEquals(Set.of(new MethodIdentity("example.Production" + type, "value", "()I")), coverage.coveredMethods());
        }
        byte[] published = Files.readAllBytes(mapPath());
        for (String change : List.of("A", "B", "AB", "C", "none", "broken-A")) {
            for (String type : List.of("A", "B", "C"))
                production(type, change.equals("broken-A") && type.equals("A") ? "2" : change.contains(type) ? "Math.abs(-1)" : "1");
            git("add", "."); git("commit", "--allow-empty", "-qm", change);
            String head = git("rev-parse", "HEAD");
            boolean broken = change.equals("broken-A");
            Set<String> expected = change.equals("none") ? Set.of() : change.equals("C") ? Set.of(OTHER) : PAIR;
            discover(head);
            Path preview = root.resolve("evidence/preview-" + change + ".json");
            cli("select-tests", "--map", mapPath().toString(), "--project-dir", root.toString(),
                    "--head-inventory", inventoryPath().toString(), "--integration-revision", base,
                    "--pr-base-revision", base, "--pr-head-revision", head, "--output", preview.toString());
            assertDecision(preview, expected);
            clearResults();
            Run selected = selected(base, head);
            assertEquals(broken, selected.exit() != 0, selected.output());
            assertDecision(decisionPath(), expected);
            assertExecutions(expected, broken);
            if (broken) {
                String selectedFailure = failingMessage();
                assertTrue(selectedFailure.contains("overload-A"), selectedFailure);
                assertTrue(selectedFailure.contains("expected: <1> but was: <2>"), selectedFailure);
                clearResults();
                Run full = ordinary();
                assertNotEquals(0, full.exit(), full.output());
                assertExecutions(ALL, true);
                assertEquals(selectedFailure, failingMessage(), "The same assertion must fail, not the plan validator");
            }
            assertArrayEquals(published, Files.readAllBytes(mapPath()), "Selection must not rewrite coverage");
            System.out.println("OVERLOAD " + collector + " " + change + " selected=" + expected + " exit=" + selected.exit());
        }
    }

    private void assertDecision(Path file, Set<String> expected) throws Exception {
        var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        if (json.has("selectionOutput")) json = json.getAsJsonObject("selectionOutput");
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", json.get("status").getAsString(), json.toString());
        Set<String> actual = new TreeSet<>();
        json.getAsJsonArray("selectedExecutableTests").forEach(v -> actual.add(v.getAsString()));
        assertEquals(expected, actual, json.toString());
    }
    private void assertExecutions(Set<String> expected, boolean broken) throws Exception {
        Path marker = root.resolve("executed.txt");
        List<String> observed = Files.exists(marker) ? Files.readAllLines(marker) : List.of();
        assertEquals(expected.stream().sorted().toList(), observed.stream().map(s -> TARGET + "::example.OverloadTest#" + s).sorted().toList());
        var cases = xmlCases();
        assertEquals(expected.size(), cases.size(), "One invocation per declared fixture identity");
        Set<String> names = new TreeSet<>();
        for (var test : cases) names.add(test.getAttribute("name"));
        if (expected.contains(INT)) assertTrue(names.contains("check(int)[1]"), names.toString());
        if (expected.contains(STRING)) assertTrue(names.contains("check(String)[1]"), names.toString());
        assertEquals(broken ? 1 : 0, cases.stream().filter(t -> t.getElementsByTagName("failure").getLength() > 0).count());
    }
    private List<org.w3c.dom.Element> xmlCases() throws Exception {
        var result = new ArrayList<org.w3c.dom.Element>();
        if (!Files.isDirectory(reportsPath())) return result;
        try (var files = Files.list(reportsPath())) {
            for (Path file : files.filter(p -> p.getFileName().toString().startsWith("TEST-") && p.toString().endsWith(".xml")).toList()) {
                var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                var tests = factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("testcase");
                for (int i = 0; i < tests.getLength(); i++) result.add((org.w3c.dom.Element) tests.item(i));
            }
        }
        return result;
    }
    private String failingMessage() throws Exception {
        for (var test : xmlCases()) if (test.getElementsByTagName("failure").getLength() > 0) {
            assertEquals("check(int)[1]", test.getAttribute("name"));
            return ((org.w3c.dom.Element) test.getElementsByTagName("failure").item(0)).getAttribute("message");
        }
        fail("Missing assertion failure"); return "";
    }
    private void clearResults() throws Exception {
        Files.deleteIfExists(root.resolve("executed.txt"));
        if (Files.exists(reportsPath())) try (var files = Files.walk(reportsPath())) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
    private void sources() throws Exception {
        for (String type : List.of("A", "B", "C")) production(type, "1");
        write("src/test/java/example/OverloadTest.java", """
                package example;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class OverloadTest {
                    @ParameterizedTest(name = "signature-int") @ValueSource(ints = 1)
                    void check(int value) throws Exception { record("check(int)"); assertEquals(1, ProductionA.value(), "overload-A"); }
                    @ParameterizedTest(name = "signature-string") @ValueSource(strings = "x")
                    void check(String value) throws Exception { record("check(java.lang.String)"); assertEquals(1, ProductionB.value(), "overload-B"); }
                    @Test void unrelated() throws Exception { record("unrelated"); assertEquals(1, ProductionC.value()); }
                    static void record(String identity) throws Exception {
                        java.nio.file.Files.writeString(java.nio.file.Path.of("executed.txt"), identity + "\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                    }
                }
                """);
        write(".gitignore", "build/\ntarget/\n.gradle/\n.stp/\nevidence/\nexecuted.txt\nfunctional-test-settings.xml\n");
    }
    private void production(String type, String expression) throws Exception {
        write("src/main/java/example/Production" + type + ".java",
                "package example; class Production" + type + " { static int value() { return " + expression + "; } }\n");
    }
    private void write(String file, String text) throws Exception {
        Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text);
    }
    private static Set<String> strings(Collection<ExecutableTestIdentity> ids) {
        var result = new TreeSet<String>(); ids.forEach(id -> result.add(id.toString())); return result;
    }
    private Run command(List<String> command) throws Exception {
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        int exit = process.waitFor();
        Path log = root.resolve("evidence/command-" + (++invocation) + ".log"); Files.createDirectories(log.getParent());
        Files.writeString(log, command + "\nexit=" + exit + "\n" + output);
        return new Run(exit, output);
    }
    private static void success(Run run) { assertEquals(0, run.exit(), run.output()); }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var run = command(command); success(run); return run.output().trim();
    }
    private void cli(String... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("stp.test.cli.jar")));
        command.addAll(List.of(args)); success(command(command));
    }

    private static final String PLUGIN = "com.sap.oss.smart-test-picker:smart-test-picker-maven:"
            + System.getProperty("smartTestPicker.version") + ":";
    private Path inventoryPath() { return root.resolve(".stp/head-test-inventory.json"); }
    private Path fragmentPath() { return root.resolve("target/aggregate.json"); }
    private Path mapPath() { return root.resolve("target/test-coverage-map.json"); }
    private Path decisionPath() { return root.resolve("target/selected-tests.json"); }
    private Path reportsPath() { return root.resolve("target/surefire-reports"); }
    private void fixture() throws Exception {
        sources();
        String version = System.getProperty("smartTestPicker.version");
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion><groupId>example</groupId><artifactId>overloads</artifactId><version>1</version>
                  <properties><maven.compiler.release>17</maven.compiler.release></properties>
                  <dependencies>
                    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.9.3</version><scope>test</scope></dependency>
                    %s
                  </dependencies>
                  <build><plugins>
                    <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version></plugin>
                    <plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version>
                      <configuration><systemPropertyVariables><stp.exec.dir>${project.build.directory}/jacoco</stp.exec.dir></systemPropertyVariables></configuration>
                    </plugin>
                    <plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId><version>%s</version></plugin>
                  </plugins></build>
                  <profiles><profile><id>mapping</id><build><plugins>
                    %s
                    <plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId>
                      <configuration><moduleFragmentOutput>${smartTestPicker.moduleFragmentOutput}</moduleFragmentOutput>
                        <moduleEvidenceOutput>${smartTestPicker.moduleEvidenceOutput}</moduleEvidenceOutput></configuration>
                      <executions><execution><id>fragment</id><phase>verify</phase>
                        <goals><goal>generate-reports</goal><goal>generate-coverage-fragment</goal></goals>
                      </execution></executions>
                    </plugin>
                  </plugins></build></profile></profiles>
                </project>
                """.formatted(collector.equals("JACOCO") ? "<dependency><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-core</artifactId><version>"
                        + version + "</version><scope>test</scope></dependency>" : "", version,
                    collector.equals("JACOCO") ? "<plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId><version>0.8.13</version>"
                        + "<executions><execution><goals><goal>prepare-agent</goal></goals></execution></executions></plugin>" : ""));
    }
    private Run maven(String... args) throws Exception {
        var result = ReactorHeadTestInventoryMojoIntegrationTest.maven(root, args);
        Files.writeString(root.resolve("evidence/maven-" + (++invocation) + ".log"), List.of(args) + "\n" + result.output());
        return new Run(result.exitCode(), result.output());
    }
    private void discover(String revision) throws Exception {
        success(maven("process-test-classes", PLUGIN + "generate-reactor-head-test-inventory", "-DsmartTestPicker.prHeadRevision=" + revision));
    }
    private void mapping(String revision, Path assignment) throws Exception {
        success(maven("-Pmapping", PLUGIN + "prepare-reactor-executable-mapping", "verify", PLUGIN + "aggregate-reactor-coverage-fragment",
                "-DsmartTestPicker.testsFile=" + assignment, "-DsmartTestPicker.revision=" + revision, "-DsmartTestPicker.shardId=0",
                "-DsmartTestPicker.coverageCollector=" + collector, "-DsmartTestPicker.fragmentOutput=" + fragmentPath(),
                "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/aggregate-evidence.json")));
    }
    private Run selected(String base, String head) throws Exception {
        return maven("test-compile", PLUGIN + "smart-test", "-DsmartTestPicker.integrationRevision=" + base,
                "-DsmartTestPicker.prBaseRevision=" + base, "-DsmartTestPicker.prHeadRevision=" + head);
    }
    private Run ordinary() throws Exception { return maven("test"); }

}

