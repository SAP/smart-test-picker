// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.sap.oss.smarttestpicker.maven.ReactorHeadTestInventoryMojoIntegrationTest.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeInventoryBoundaryIntegrationTest {
    @TempDir Path temporary;
    private static final String GOAL = "com.sap.oss.smart-test-picker:smart-test-picker-maven:"
            + System.getProperty("smartTestPicker.version") + ":generate-reactor-head-test-inventory";

    @Test void distinctJUnitRuntimesAndEmptyModulesRemainIsolated() throws Exception {
        Path root = fixture("junit-version-reactor"); String head = initialize(root);
        var result = maven(root, "process-test-classes", GOAL, "-DsmartTestPicker.prHeadRevision=" + head, "-X");
        assertEquals(0, result.exitCode(), result.output());
        assertEquals(Set.of("maven:module-a::versions.a.OlderTests#older",
                "maven:module-a::versions.a.OlderTests$NestedTests#nested",
                "maven:module-b::versions.b.NewerTests#parameterized(java.lang.String)"), identities(root));
        assertTrue(result.output().contains("junit-jupiter-api-5.9.3.jar"), result.output());
        assertTrue(result.output().contains("junit-jupiter-api-5.10.2.jar"), result.output());
        assertNoExecution(root);
    }

    @Test void brokenRuntimeNamesItsModuleAndRemovesStaleInventory() throws Exception {
        Path root = fixture("junit-version-reactor"); String head = initialize(root);
        Files.createDirectories(inventory(root).getParent()); Files.writeString(inventory(root), "stale");
        var result = maven(root, "process-test-classes", "-Pbroken", GOAL,
                "-DsmartTestPicker.prHeadRevision=" + head, "-X");
        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("module-broken"), result.output());
        assertTrue(result.output().contains("junit-jupiter-api-5.9.3.jar"), result.output());
        assertTrue(result.output().contains("junit-jupiter-engine-5.10.2.jar"), result.output());
        assertFalse(Files.exists(inventory(root)));
        assertNoExecution(root);
    }

    @Test void dependencyTestClassesAreNotAssignedToTheConsumerButLocalCopiesKeepTheirTargets() throws Exception {
        Path root = fixture("duplicate-ownership-reactor"); String head = initialize(root);
        var first = maven(root, "package", GOAL, "-DskipTests", "-DsmartTestPicker.prHeadRevision=" + head);
        assertEquals(0, first.exitCode(), first.output());
        assertEquals(Set.of("maven:module-source::shared.SharedTests#shared",
                "maven:module-consumer::consumer.ConsumerTests#uniqueConsumer"), identities(root));
        var second = maven(root, "package", "-Pconflict", GOAL, "-DskipTests", "-DsmartTestPicker.prHeadRevision=" + head);
        assertEquals(0, second.exitCode(), second.output());
        assertEquals(Set.of("maven:module-source::shared.SharedTests#shared",
                "maven:module-consumer::consumer.ConsumerTests#uniqueConsumer",
                "maven:module-conflict::shared.SharedTests#shared"), identities(root));
        assertNoExecution(root);
    }

    @Test void missingCompiledOutputAndWrongRevisionRemoveStaleInventory() throws Exception {
        Path root = fixture("junit-version-reactor"); String head = initialize(root);
        for (String revision : List.of(head, "0".repeat(40))) {
            Files.createDirectories(inventory(root).getParent()); Files.writeString(inventory(root), "stale");
            var result = maven(root, GOAL, "-DsmartTestPicker.prHeadRevision=" + revision);
            assertNotEquals(0, result.exitCode(), result.output());
            assertTrue(result.output().contains(revision.equals(head)
                    ? "No compiled Maven test output" : "revision"), result.output());
            assertFalse(Files.exists(inventory(root)));
        }
    }

    @Test void logicalOnlyInventoryGoalIsUnavailable() throws Exception {
        Path root = fixture("junit-version-reactor");
        var result = maven(root, GOAL.replace("generate-reactor-head-test-inventory", "generate-head-test-inventory"));
        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("Could not find goal 'generate-head-test-inventory'"), result.output());
        assertFalse(Files.exists(root.resolve("target/head-test-inventory.json")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"generate-reports", "generate-coverage-fragment",
            "generate-reactor-head-test-inventory", "aggregate-reactor-coverage-fragment"})
    void malformedCoverageSchemaIsRejectedByTheActualGoalBinding(String goal) throws Exception {
        Path root = fixture("schema-v3-reactor");
        Path fragment = root.resolve("target/rejected-fragment.json");
        for (String schema : List.of("invalid", "3.5")) {
            var result = maven(root, GOAL.replace("generate-reactor-head-test-inventory", goal),
                    "-DsmartTestPicker.schemaVersion=" + schema, "-DsmartTestPicker.coverageCollector=ASM",
                    "-DsmartTestPicker.fragmentOutput=" + fragment,
                    "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/rejected-evidence.json"));
            assertNotEquals(0, result.exitCode(), result.output());
            assertTrue(result.output().contains(goal), result.output());
            assertTrue(result.output().contains("schemaVersion"), result.output());
            assertTrue(result.output().contains(schema), result.output());
            assertFalse(Files.exists(fragment));
            assertFalse(Files.exists(inventory(root)));
            assertNoExecution(root);
        }
    }

    private Path fixture(String name) throws Exception {
        Path root = copyFixture(name, temporary.resolve(name));
        Path pom = root.resolve("pom.xml");
        String text = Files.readString(pom);
        Files.writeString(pom, text.replace("<pluginManagement><plugins>", "<pluginManagement><plugins>"
                + "<plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version></plugin>"));
        return root;
    }
    private static Path inventory(Path root) { return root.resolve(".stp/head-test-inventory.json"); }
    private static Set<String> identities(Path root) throws Exception {
        return new ExecutableHeadTestInventoryCodec().read(inventory(root).toFile()).runnableTests().stream()
                .map(Object::toString).collect(java.util.stream.Collectors.toSet());
    }
    private static void assertNoExecution(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().equals("surefire-reports")));
        }
    }
    private static String initialize(Path root) throws Exception {
        git(root, "init", "-q"); git(root, "config", "user.name", "Test"); git(root, "config", "user.email", "test@example.com");
        git(root, "config", "commit.gpgsign", "false"); git(root, "config", "tag.gpgsign", "false");
        git(root, "add", "."); git(root, "commit", "-qm", "fixture"); return git(root, "rev-parse", "HEAD");
    }
    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
