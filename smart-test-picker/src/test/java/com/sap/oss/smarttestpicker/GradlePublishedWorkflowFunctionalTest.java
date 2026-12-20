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

/** Real collection and CLI publication, followed by native selection and concrete test execution. */
class GradlePublishedWorkflowFunctionalTest {
    @TempDir Path temporary;
    private Path root;
    private Path evidence;
    private String base;
    private int invocation;
    private static final Set<String> BOTH = Set.of("a", "b");

    @Test void publishedCoverageDrivesConsecutiveHeadsWithStrictCacheReuse() throws Exception {
        fixture();
        base = git("rev-parse", "HEAD");
        gradle(false, "generateGradleExecutableHeadTestInventory", "-Dstp.executableInventoryDiscovery=true", "-Dstp.revision=" + base);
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
        var fullFailure = gradle(true, ":module-a:test", ":module-b:test", "-Dstp.executableInventoryDiscovery=true", "--rerun-tasks");
        assertTrue(fullFailure.getOutput().contains("ServiceTest"), fullFailure.getOutput());
        assertTrue(Files.readString(marker("a")).contains("works"));
        selectedRun(paired, broken, Set.of("a"), false, true, "", true);
        // A failed inventory binding must invalidate the previous successful executable decision.
        var tampered = gradle(true, "selectTests", "-Dfixture.base=" + base, "-Dfixture.head=" + broken,
                "-Dfixture.map=" + paired, "-Dfixture.badInventory=true", "--no-configuration-cache", "--rerun-tasks");
        assertTrue(tampered.getOutput().contains("revision"), tampered.getOutput());
        assertFalse(Files.exists(root.resolve("build/selected-tests.json")));
        clearMarkers();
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
