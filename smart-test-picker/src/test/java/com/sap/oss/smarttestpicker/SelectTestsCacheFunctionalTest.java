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
import com.sap.oss.smarttestpicker.selector.*;
import org.gradle.testkit.runner.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Focused task-input tests; production collection/publication is covered independently. */
class SelectTestsCacheFunctionalTest {
    @TempDir Path root;
    private static final ExecutableTestIdentity A = ExecutableTestIdentity.parse("gradle::a:test::example.ServiceTest#works");
    private static final ExecutableTestIdentity B = ExecutableTestIdentity.parse("gradle::b:test::example.ServiceTest#works");
    private String base, head;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void strictCacheRestoresRootAndSubprojectSelection(boolean child) throws Exception {
        fixture();
        writeMap(A);
        var first = run(child, false, true);
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        assertSelected(child, Set.of(A));
        var second = run(child, false, true);
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertEquals(TaskOutcome.SUCCESS, second.task(child ? ":child:choose" : ":choose").getOutcome());
        assertSelected(child, Set.of(A));
    }

    @Test void replacingMapAndInventoryAtSamePathsChangesDecision() throws Exception {
        fixture();
        writeMap(A);
        run(false, false, false); assertSelected(false, Set.of(A));
        writeMap(B);
        var replaced = run(false, false, false);
        assertEquals(TaskOutcome.SUCCESS, replaced.task(":choose").getOutcome());
        assertSelected(false, Set.of(B));
        inventory(head, Set.of(A));
        run(false, false, false); assertSelected(false, Set.of());
    }

    @Test void emptyCoverageRemainsMandatoryAcrossCacheReuse() throws Exception {
        fixture(); writeMap(A, true);
        var first = run(false, false, true);
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        assertSelected(false, Set.of(A, B));
        var second = run(false, false, true);
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertEquals(TaskOutcome.SUCCESS, second.task(":choose").getOutcome());
        assertSelected(false, Set.of(A, B));
    }

    @Test void invalidInventoryRemovesPreviousSuccessfulDecision() throws Exception {
        fixture(); writeMap(A);
        run(false, false, false); assertSelected(false, Set.of(A));
        inventory(base, Set.of(A, B));
        var result = run(false, true, false);
        assertTrue(result.getOutput().contains("HEAD_INVENTORY_REVISION_MISMATCH"), result.getOutput());
        assertFalse(Files.exists(root.resolve("build/selected.json")));
        assertEquals("ERROR", JsonParser.parseString(Files.readString(root.resolve("build/result.json")))
                .getAsJsonObject().get("status").getAsString());
    }

    @Test void triggerAndDistancePolicyRemainEffectiveAcrossCacheReuse() throws Exception {
        fixture(); writeMap(A);
        git("commit", "--allow-empty", "-qm", "second head"); head = git("rev-parse", "HEAD");
        inventory(head, Set.of(A, B));
        run(false, false, true); assertSelected(false, Set.of(A));
        run(false, false, true, "-Dfixture.trigger=**/Production.java"); assertStatus("FULL_SUITE");
        run(false, false, true, "-Dfixture.distance=1"); assertStatus("FULL_SUITE");
        run(false, false, true); assertSelected(false, Set.of(A));
    }

    private void fixture() throws Exception {
        write("settings.gradle", "rootProject.name='selection-inputs'\ninclude 'child'\n");
        Files.createDirectories(root.resolve("child"));
        write("build.gradle", """
                plugins { id 'com.sap.oss.smart-test-picker' apply false }
                allprojects {
                    tasks.register('choose', com.sap.oss.smarttestpicker.SelectTestsTask) {
                        coverageMapFile = rootProject.layout.projectDirectory.file('inputs/map.json.gz')
                        headTestInventoryFile = rootProject.layout.projectDirectory.file('inputs/inventory.json')
                        selectedTestsFile = layout.buildDirectory.file('selected.json')
                        explicitResultFile = layout.buildDirectory.file('result.json')
                        integrationRevision = providers.systemProperty('fixture.base')
                        prBaseRevision = providers.systemProperty('fixture.base')
                        prHeadRevision = providers.systemProperty('fixture.head')
                        maxCommitDistance = providers.systemProperty('fixture.distance').map { Integer.parseInt(it) }.orElse(100)
                        fullSuiteTriggers = providers.systemProperty('fixture.trigger').map { [it] }.orElse([])
                    }
                }
                """);
        write(".gitignore", "**/build/\n.gradle/\ninputs/\n");
        write("src/main/java/example/Production.java", "package example; class Production { int value() { return 1; } }\n");
        write("src/main/java/example/Unrelated.java", "package example; class Unrelated { int value() { return 2; } }\n");
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        git("add", "."); git("commit", "-qm", "base"); base = git("rev-parse", "HEAD");
        write("src/main/java/example/Production.java", "package example; class Production { int value() { return Math.abs(-1); } }\n");
        git("add", "."); git("commit", "-qm", "head"); head = git("rev-parse", "HEAD");
        Files.createDirectories(root.resolve("inputs")); inventory(head, Set.of(A, B));
    }

    private void writeMap(ExecutableTestIdentity covered) throws Exception {
        writeMap(covered, false);
    }
    private void writeMap(ExecutableTestIdentity covered, boolean emptyOther) throws Exception {
        var shard = new ShardId("one"); var ids = Set.of(A, B);
        var tests = new TreeMap<ExecutableTestIdentity, TestCoverage>();
        // Cache invalidation needs a known unrelated trace, distinct from mandatory empty coverage.
        for (var id : ids) {
            boolean empty = emptyOther && !id.equals(covered);
            tests.put(id, new TestCoverage(empty ? Set.of() : Set.of(id.equals(covered) ? "example.Production" : "example.Unrelated"),
                    Set.of(), TestOutcome.PASS, empty ? CollectionStatus.COLLECTED_EMPTY : CollectionStatus.COLLECTED_WITH_COVERAGE));
        }
        var completeness = new ExecutableCompleteness(ids, ids, Set.of(shard), Set.of(shard),
                Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        new ExecutableCoverageMapCodec().write(new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
                new GeneratorProvenance("test", null, null, "17"), tests, List.of(), List.of(), completeness,
                new MapStatistics(2, 2, 0, 0, emptyOther ? 1 : 2, 0), CoverageMapLifecycleState.PUBLISHED, null), root.resolve("inputs/map.json.gz"));
    }
    private void inventory(String revision, Set<ExecutableTestIdentity> ids) throws Exception {
        new ExecutableHeadTestInventoryCodec().write(root.resolve("inputs/inventory.json").toFile(),
                ExecutableHeadTestInventory.atRevision(revision, ids));
    }
    private BuildResult run(boolean child, boolean fail, boolean cache, String... extra) {
        var args = new ArrayList<>(List.of(child ? ":child:choose" : ":choose", "-Dfixture.base=" + base,
                "-Dfixture.head=" + head, "--stacktrace", "--no-build-cache"));
        if (cache) args.addAll(List.of("--configuration-cache", "--configuration-cache-problems=fail", "--rerun-tasks"));
        else args.add("--no-configuration-cache");
        args.addAll(List.of(extra));
        var runner = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath().withArguments(args);
        return fail ? runner.buildAndFail() : runner.build();
    }
    private void assertSelected(boolean child, Set<ExecutableTestIdentity> expected) throws Exception {
        var output = JsonParser.parseString(Files.readString(root.resolve((child ? "child/" : "") + "build/selected.json"))).getAsJsonObject();
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", output.get("status").getAsString());
        var actual = new TreeSet<String>(); output.getAsJsonArray("selectedExecutableTests").forEach(v -> actual.add(v.getAsString()));
        assertEquals(new TreeSet<>(expected.stream().map(Object::toString).toList()), actual);
    }
    private void assertStatus(String status) throws Exception {
        assertEquals(status, JsonParser.parseString(Files.readString(root.resolve("build/selected.json"))).getAsJsonObject().get("status").getAsString());
    }
    private void write(String name, String content) throws Exception {
        Path path = root.resolve(name); Files.createDirectories(path.getParent()); Files.writeString(path, content);
    }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
