// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Native schema-v3 test source changes select whole binary families without production coverage. */
class NestedTestSourceSelectionTest {
    @TempDir Path root;
    private static final TestCoverage EMPTY = new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS,
            CollectionStatus.COLLECTED_EMPTY);
    private static final ShardId SHARD = new ShardId("one");
    private static final GeneratorProvenance GENERATOR = new GeneratorProvenance("test", null, null, "17");

    @ParameterizedTest
    @CsvSource({
            "example.OuterTest, example.OuterTest, true",
            "example.OuterTest, example.OuterTest$Inner, true",
            "example.OuterTest, example.OuterTest$Inner$Deep, true",
            "example.OuterTest, example.OuterTest$Sibling, true",
            "example.OuterTest, example.OuterTestExtra$Inner, false",
            "example.OuterTest, other.OuterTest$Inner, false",
            "example.OuterTest, example.OuterTest.Inner, false",
            "example.Outer$Spec, example.Outer$Spec, true",
            "example.Outer$Spec, example.Outer$Spec$Inner, true",
            "example.Outer$Spec, example.Outer$Specs, false",
            "example.Outer$Spec, example.Outer$Other, false",
            "example$pkg.OuterTest, example$pkg.OuterTest$Inner, true",
            "example, example$pkg.OuterTest$Inner, false",
            "example.OuterTest, example.OuterTest$pkg.Inner, false"
    })
    void committedSourceChangeMatchesBinaryBoundariesInNativeV3(String source, String binary, boolean matches)
            throws Exception {
        String path = "src/test/java/" + source.replace('.', '/') + ".java";
        init(path);
        String base = git("rev-parse", "HEAD");
        var test = new TestIdentity(binary, "parameterized", "java.lang.String");
        // Keep the source represented, so unrelated candidate names test matching rather than helper fallback.
        var represented = new TestIdentity(source + "$Control", "control");
        Set<TestIdentity> tests = Set.of(test, represented);
        Path executable = executableMap(base, tests);
        write(path, "// assertion changed\n");
        String head = commit();
        var ids = occurrences(tests);
        var v3 = new ExplicitPrSelectorFlow().selectExecutable(executable.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(head, ids), base, base, head, 20, List.of());
        assertEquals(Set.of(source), v3.executableContext().orElseThrow().changedTestContainers());
        assertTrue(v3.executableContext().orElseThrow().changedClasses().isEmpty(),
                "Only the changed test source may explain selection");
        assertTrue(v3.executableContext().orElseThrow().map().unmapped().isEmpty());
        assertEquals(ids, v3.executableContext().orElseThrow().map().completeness().expectedTests(),
                "No new occurrence may hide a missed changed test");
        assertEquals("SELECTED", v3.output().orElseThrow().getStatus());
        assertEquals(occurrences(matches ? tests : Set.of(represented)).stream().map(Object::toString).sorted().toList(),
                v3.output().orElseThrow().getSelectedExecutableTests());
    }

    @Test void committedEditSelectsAllCurrentFamilyMembersAndExcludesObsoleteMethods() throws Exception {
        String path = "src/test/java/example/OuterTest.java";
        init(path);
        String base = git("rev-parse", "HEAD");
        var direct = TestIdentity.parse("example.OuterTest#direct");
        var old = TestIdentity.parse("example.OuterTest$Inner#old");
        var renamed = TestIdentity.parse("example.OuterTest$Inner#renamed");
        var deep = TestIdentity.parse("example.OuterTest$Inner$Deep#deep");
        var sibling = TestIdentity.parse("example.OuterTest$Sibling#sibling");
        var unrelated = TestIdentity.parse("example.OuterTestExtra$Inner#unrelated");
        Set<TestIdentity> before = Set.of(direct, old, deep, sibling, unrelated);
        Set<TestIdentity> after = Set.of(direct, renamed, deep, sibling, unrelated);
        Set<TestIdentity> family = Set.of(direct, renamed, deep, sibling);
        Path executable = executableMap(base, before);
        write(path, "// rename a method and change outer setup\n");
        String head = commit();
        var v3 = new ExplicitPrSelectorFlow().selectExecutable(executable.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(head, occurrences(after)), base, base, head, 20, List.of());
        assertEquals(Set.of("example.OuterTest"), v3.executableContext().orElseThrow().changedTestContainers());
        assertEquals(occurrences(family).stream().map(Object::toString).sorted().toList(),
                v3.output().orElseThrow().getSelectedExecutableTests());
    }

    @Test void productionOwnershipStaysTargetSpecificAndSourceChangesUnionWithoutDuplicates() throws Exception {
        String path = "module-a/src/test/java/example/OuterTest.java";
        init(path);
        write("src/main/java/example/Other.java", "// original production\n");
        String base = commit();
        var nested = TestIdentity.parse("example.OuterTest$Inner#nested");
        // Isolate direct target ownership from the mandatory empty-coverage policy.
        Path map = executableMap(base, Set.of(nested), new TestCoverage(Set.of("example.Unrelated"),
                Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE));
        var ids = occurrences(Set.of(nested));
        var a = ids.stream().filter(id -> id.target().targetId().equals(":a:test")).findFirst().orElseThrow();
        var flow = new ExplicitPrSelectorFlow();
        var unchanged = flow.selectExecutable(map.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(base, ids), base, base, base, 20, List.of());
        assertEquals("NONE", unchanged.output().orElseThrow().getStatus());
        write("src/main/java/example/Other.java", "// production changed\n");
        String head = commit();
        var production = flow.selectExecutable(map.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(head, ids), base, base, head, 20, List.of());
        assertEquals(List.of(a.toString()), production.output().orElseThrow().getSelectedExecutableTests());
        write(path, "// shared source changes, module path does not imply unique ownership\n");
        head = commit();
        var both = flow.selectExecutable(map.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(head, ids), base, base, head, 20, List.of());
        assertEquals(ids.stream().map(Object::toString).sorted().toList(), both.output().orElseThrow().getSelectedExecutableTests());
    }

    private Path executableMap(String revision, Set<TestIdentity> logical) throws Exception {
        return executableMap(revision, logical, EMPTY);
    }

    private Path executableMap(String revision, Set<TestIdentity> logical, TestCoverage otherTarget) throws Exception {
        var ids = occurrences(logical);
        var tests = new TreeMap<ExecutableTestIdentity, TestCoverage>();
        var edge = new TestCoverage(Set.of("example.Other"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
        ids.forEach(id -> tests.put(id, id.target().targetId().equals(":a:test") ? edge : otherTarget));
        var complete = new ExecutableCompleteness(ids, ids, Set.of(SHARD), Set.of(SHARD), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        var map = new ExecutableCoverageMap(3, new CoverageMapRevision(revision), Instant.EPOCH, GENERATOR, tests, List.of(),
                List.of(), complete, new MapStatistics(ids.size(), ids.size(), 0, 0, logical.size(), 0), CoverageMapLifecycleState.PUBLISHED, null);
        Path file = root.resolve("evidence/v3.json.gz"); new ExecutableCoverageMapCodec().write(map, file); return file;
    }
    private static Set<ExecutableTestIdentity> occurrences(Set<TestIdentity> tests) {
        Set<ExecutableTestIdentity> ids = new TreeSet<>();
        for (String target : List.of(":a:test", ":b:test")) for (var test : tests)
            ids.add(new ExecutableTestIdentity(new ExecutionTarget(BuildTool.GRADLE, target), test));
        return ids;
    }
    private void init(String path) throws Exception {
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        write(".gitignore", "evidence/\n"); Files.createDirectories(root.resolve("evidence"));
        write(path, "// original test source\n"); commit();
    }
    private void write(String name, String content) throws Exception {
        Path file = root.resolve(name); Files.createDirectories(file.getParent()); Files.writeString(file, content);
    }
    private String commit() throws Exception { git("add", "."); git("commit", "-qm", "fixture change"); return git("rev-parse", "HEAD"); }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
