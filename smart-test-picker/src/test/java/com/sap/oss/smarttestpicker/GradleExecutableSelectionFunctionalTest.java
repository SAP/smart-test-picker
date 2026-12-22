// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Selection must execute exactly the chosen occurrences, even with identical logical names. */
class GradleExecutableSelectionFunctionalTest {
    @TempDir Path temporary;
    private static final TestIdentity TEST = new TestIdentity("example.ServiceTest", "works");

    @ParameterizedTest
    @ValueSource(strings = {"a", "b", "both", "new", "unmapped", "setup", "none", "trigger", "dependency", "stale", "child-plugins", "narrow-method"})
    void executesOnlySelectedTargets(String scenario) throws Exception {
        assertSelectionAndExecution(scenario);
    }

    @ParameterizedTest
    @ValueSource(strings = {"setup-empty", "empty-sibling", "empty-no-change"})
    void executesMandatoryEmptyCoverageOnlyForProductionChanges(String scenario) throws Exception {
        assertSelectionAndExecution(scenario);
    }

    private void assertSelectionAndExecution(String scenario) throws Exception {
        Path root = fixture();
        boolean setupScenario = scenario.equals("setup") || scenario.equals("setup-empty");
        boolean siblingScenario = scenario.equals("narrow-method") || scenario.equals("empty-sibling");
        if (setupScenario || scenario.equals("empty-no-change")) {
            for (String module : List.of("a", "b")) {
                Path source = root.resolve("module-" + module + "/src/test/java/example/ServiceTest.java");
                String production = "Production" + module.toUpperCase(Locale.ROOT);
                String text = Files.readString(source).replace(
                        "org.junit.jupiter.api.Assertions.assertEquals(1, " + production + ".value());",
                        scenario.equals("setup") ? "Unrelated.value();" : "");
                if (setupScenario) text = text.replace("public class ServiceTest {", "public class ServiceTest {\n"
                        + "@org.junit.jupiter.api.BeforeAll static void setup() { org.junit.jupiter.api.Assertions.assertEquals(1, "
                        + production + ".value()); }\n");
                Files.writeString(source, text);
            }
            git(root, "add", "."); git(root, "commit", "-qm", "separate setup from per-test coverage");
        }
        if (siblingScenario) {
            Path source = root.resolve("module-a/src/test/java/example/ServiceTest.java");
            Files.writeString(source, Files.readString(source).replace("public class ServiceTest {", """
                    public class ServiceTest {
                        @org.junit.jupiter.api.Test void unaffected() throws Exception {
                            %s
                            java.nio.file.Files.writeString(java.nio.file.Path.of("build/executed.txt"), "unaffected\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                        }
                    """.formatted(scenario.equals("narrow-method") ? "Unrelated.value();" : "")));
            git(root, "add", "."); git(root, "commit", "-qm", "unaffected sibling method");
        }
        if (scenario.equals("child-plugins")) {
            Files.writeString(root.resolve("build.gradle"), Files.readString(root.resolve("build.gradle"))
                    .replace("apply plugin: 'java'", "apply plugin: 'java'\n    apply plugin: 'com.sap.oss.smart-test-picker'"));
            git(root, "add", "."); git(root, "commit", "-qm", "plugins in child projects");
        }
        if (scenario.equals("dependency")) {
            Files.writeString(root.resolve("build.gradle"), "\nproject(':module-b') { test { dependsOn ':module-a:test' } }\n", StandardOpenOption.APPEND);
            git(root, "add", "."); git(root, "commit", "-qm", "test dependency");
        }
        String base = git(root, "rev-parse", "HEAD");
        var a = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.GRADLE, ":module-a:test"), TEST);
        var b = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.GRADLE, ":module-b:test"), TEST);
        var baseline = new TreeSet<>(scenario.equals("new") ? Set.of(a) : Set.of(a, b));
        var sibling = new ExecutableTestIdentity(a.target(), new TestIdentity(TEST.className(), "unaffected"));
        if (siblingScenario) baseline.add(sibling);
        var mapped = new TreeMap<ExecutableTestIdentity, TestCoverage>();
        baseline.forEach(id -> {
            // Empty coverage is mandatory on production changes; it cannot represent known unrelated coverage.
            boolean empty = scenario.equals("setup-empty") || scenario.equals("empty-no-change")
                    || scenario.equals("empty-sibling") && id.equals(sibling);
            boolean unrelated = scenario.equals("setup") || id.equals(sibling);
            mapped.put(id, new TestCoverage(empty ? Set.of() : Set.of(unrelated ? "example.Unrelated"
                    : id.equals(a) ? "example.ProductionA" : "example.ProductionB"),
                    Set.of(), TestOutcome.PASS, empty ? CollectionStatus.COLLECTED_EMPTY : CollectionStatus.COLLECTED_WITH_COVERAGE));
        });
        List<ExecutableUnmappedTest> unmapped = List.of();
        if (scenario.equals("unmapped")) { mapped.remove(b); unmapped = List.of(new ExecutableUnmappedTest(b, UnmappedReason.FAILED)); }
        List<SetupScope> setup = setupScenario ? List.of(new SetupScope("setup-a", SetupScopeType.CONTAINER,
                Set.of("example.ProductionA"), Set.of(new TestContainer(TEST.className())), a.target()),
                new SetupScope("setup-b", SetupScopeType.CONTAINER,
                        Set.of("example.ProductionB"), Set.of(new TestContainer(TEST.className())), b.target())) : List.of();
        ShardId shard = new ShardId("one");
        var complete = new ExecutableCompleteness(baseline, baseline, Set.of(shard), Set.of(shard),
                Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        var map = new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
                new GeneratorProvenance("test", "test", "test", "17"), mapped, unmapped, setup, complete,
                new MapStatistics(baseline.size(), mapped.size(), unmapped.size(), setup.size(), 0, 0), CoverageMapLifecycleState.PUBLISHED, null);
        for (String module : List.of("a", "b")) {
            if (scenario.equals(module) || scenario.equals("both") || Set.of("setup", "setup-empty", "empty-sibling", "trigger", "stale", "child-plugins", "narrow-method").contains(scenario) && module.equals("a")
                    || scenario.equals("dependency") && module.equals("b")) {
                Path source = root.resolve("module-" + module + "/src/main/java/example/Production" + module.toUpperCase(Locale.ROOT) + ".java");
                Files.writeString(source, Files.readString(source).replace("return 1", "return Math.abs(-1)"));
            }
        }
        git(root, "add", "."); git(root, "commit", "--allow-empty", "-qm", "head");
        String head = git(root, "rev-parse", "HEAD");
        Files.createDirectories(root.resolve("build"));
        new ExecutableCoverageMapCodec().write(map, root.resolve("build/test-coverage-map.json"));
        run(root, "selectTests", base, head, scenario);
        var selected = JsonParser.parseString(Files.readString(root.resolve("build/selected-tests.json"))).getAsJsonObject();
        Set<String> expected = switch (scenario) {
            case "a", "setup", "stale", "child-plugins", "narrow-method" -> Set.of(a.toString());
            case "b", "new", "unmapped", "dependency" -> Set.of(b.toString());
            case "both", "trigger" -> Set.of(a.toString(), b.toString());
            case "setup-empty" -> Set.of(a.toString(), b.toString());
            case "empty-sibling" -> Set.of(a.toString(), sibling.toString());
            default -> Set.of();
        };
        assertEquals(scenario.equals("trigger") ? "FULL_SUITE" : expected.isEmpty() ? "NONE" : "SELECTED", selected.get("status").getAsString());
        assertEquals(scenario.equals("trigger") ? List.of() : expected.stream().sorted().toList(), java.util.stream.StreamSupport.stream(
                selected.getAsJsonArray("selectedExecutableTests").spliterator(), false).map(value -> value.getAsString()).toList());
        if (scenario.equals("stale")) {
            git(root, "commit", "--allow-empty", "-qm", "moved head");
            var failure = assertThrows(org.gradle.testkit.runner.UnexpectedBuildFailure.class,
                    () -> run(root, "smartTest", base, head, scenario));
            assertTrue(failure.getBuildResult().getOutput().contains("Workspace HEAD does not equal prHeadRevision"));
            assertFalse(Files.exists(root.resolve("module-a/build/executed.txt")));
            assertFalse(Files.exists(root.resolve("module-b/build/executed.txt")));
            return;
        }
        run(root, "smartTest", base, head, scenario);
        Set<String> executed = new TreeSet<>();
        int executionCount = 0;
        for (var identity : List.of(a, b)) {
            String module = identity.target().targetId().split(":")[1];
            Path marker = root.resolve(module + "/build/executed.txt");
            if (Files.exists(marker)) for (String method : Files.readAllLines(marker)) {
                executed.add(identity.target() + "::example.ServiceTest#" + method);
                executionCount++;
            }
        }
        assertEquals(expected, executed);
        assertEquals(expected.size(), executionCount, "Each selected occurrence executes exactly once");
    }

    private void run(Path root, String task, String base, String head, String scenario) {
        GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments(task, "-Dfixture.base=" + base, "-Dfixture.head=" + head,
                        "-Dfixture.trigger=" + scenario.equals("trigger"), "--stacktrace").build();
    }

    private Path fixture() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("multi-target"));
        write(root, "settings.gradle", "rootProject.name='selection'; include 'module-a', 'module-b'\n");
        write(root, "build.gradle", """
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
                smartTestPicker {
                    runtimeSchemaVersion = 3
                    mappingTestTasks = [':module-a:test', ':module-b:test']
                    integrationRevision = providers.systemProperty('fixture.base')
                    prBaseRevision = providers.systemProperty('fixture.base')
                    prHeadRevision = providers.systemProperty('fixture.head')
                    if (System.getProperty('fixture.trigger') == 'true') fullSuiteTriggers = ['**/ProductionA.java']
                }
                """);
        for (String module : List.of("a", "b")) {
            String production = "Production" + module.toUpperCase(Locale.ROOT);
            write(root, "module-" + module + "/src/main/java/example/" + production + ".java",
                    "package example; public class " + production + " { public static int value() { return 1; } }");
            write(root, "module-" + module + "/src/main/java/example/Unrelated.java",
                    "package example; public class Unrelated { public static int value() { return 2; } }");
            write(root, "module-" + module + "/src/test/java/example/ServiceTest.java", """
                    package example;
                    public class ServiceTest {
                        @org.junit.jupiter.api.Test void works() throws Exception {
                            org.junit.jupiter.api.Assertions.assertEquals(1, %s.value());
                            java.nio.file.Files.writeString(java.nio.file.Path.of("build/executed.txt"), "works\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                        }
                    }
                    """.formatted(production));
        }
        write(root, ".gitignore", "**/build/\n.gradle/\n");
        git(root, "init", "-q"); git(root, "config", "user.name", "Test"); git(root, "config", "user.email", "test@example.invalid");
        git(root, "config", "commit.gpgsign", "false"); git(root, "config", "tag.gpgsign", "false");
        git(root, "add", "."); git(root, "commit", "-qm", "base");
        return root;
    }
    private static void write(Path root, String file, String text) throws Exception {
        Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text);
    }
    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
