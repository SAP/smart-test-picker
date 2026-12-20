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
