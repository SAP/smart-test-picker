// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FrozenSelectionSafetyTest {
    @TempDir Path directory;
    private static final ExecutableTestIdentity TEST = ExecutableTestIdentity.parse("maven:module::example.ServiceTest#works");
    private static final ExecutableTestIdentity OVERLOAD = ExecutableTestIdentity.parse("maven:module::example.ServiceTest#works(java.lang.String)");
    private static final ShardId SHARD = new ShardId("one");

    @ParameterizedTest
    @ValueSource(strings = {"modify", "rename", "delete", "unknown", "move"})
    void frozenStructuralChangesRemainConservative(String change) throws Exception {
        Path repo = repository();
        write(repo, "src/main/java/example/Foo.java", "class Foo {}\n");
        String base = commit(repo);
        switch (change) {
            case "modify" -> write(repo, "src/main/java/example/Foo.java", "class Foo { int x; }\n");
            case "rename" -> git(repo, "mv", "src/main/java/example/Foo.java", "src/main/java/example/Bar.java");
            case "delete" -> Files.delete(repo.resolve("src/main/java/example/Foo.java"));
            case "unknown" -> write(repo, "src/main/java/example/bad-name.java", "class Bad {}\n");
            case "move" -> git(repo, "mv", "src/main/java/example/Foo.java", "Foo.java");
        }
        String head = commit(repo);
        var result = select(repo, base, head, Set.of(TEST), List.of());
        assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status(), result.reason());
        if (Set.of("unknown", "move").contains(change)) {
            assertEquals("FULL_SUITE", result.output().orElseThrow().getStatus());
        } else {
            assertEquals(change.equals("rename") ? Set.of("example.Foo", "example.Bar") : Set.of("example.Foo"),
                    result.executableContext().orElseThrow().changedClasses());
            assertEquals(List.of(TEST.toString()), result.output().orElseThrow().getSelectedExecutableTests());
        }
    }

    @Test void onlyFrozenCommitsCountEvenIfHeadAndWorktreeMove() throws Exception {
        Path repo = repository(); String base = commit(repo);
        write(repo, "src/main/java/example/Foo.java", "class Foo {}\n"); String head = commit(repo);
        write(repo, "src/main/java/example/Later.java", "class Later {}\n"); commit(repo);
        write(repo, "src/main/java/example/Staged.java", "class Staged {}\n"); git(repo, "add", ".");
        write(repo, "src/main/java/example/Untracked.java", "class Untracked {}\n");
        assertEquals(Set.of("example.Foo"), select(repo, base, head, Set.of(TEST), List.of())
                .executableContext().orElseThrow().changedClasses());
    }

    @Test void triggersAndChangedTestContainersRetainSafety() throws Exception {
        Path repo = repository(); String base = commit(repo);
        write(repo, "src/test/java/example/ServiceTest.java", "class ServiceTest {}\n");
        String head = commit(repo);
        var selected = select(repo, base, head, Set.of(TEST, OVERLOAD), List.of("docs/**"));
        assertEquals(Set.of(TEST.toString(), OVERLOAD.toString()), Set.copyOf(selected.output().orElseThrow().getSelectedExecutableTests()));
        write(repo, "config/build.yml", "changed\n"); head = commit(repo);
        for (String trigger : List.of("config/**", "[invalid")) {
            assertEquals("FULL_SUITE", select(repo, base, head, Set.of(TEST), List.of(trigger))
                    .output().orElseThrow().getStatus());
        }
    }

    @Test void positiveNonExecutionDoesNotInventNewTests() throws Exception {
        Path repo = repository(); String base = commit(repo);
        var result = select(repo, base, base, Set.of(TEST, OVERLOAD), List.of());
        assertTrue(result.output().orElseThrow().getSelectedExecutableTests().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ExecutableHeadTestInventory.atRevision(base, List.of(TEST, TEST)));
    }

    private ExplicitPrSelectionResult select(Path repo, String base, String head,
            Set<ExecutableTestIdentity> inventory, List<String> triggers) throws Exception {
        Path map = directory.resolve("map.gz");
        var completeness = new ExecutableCompleteness(Set.of(TEST, OVERLOAD), Set.of(TEST, OVERLOAD),
                Set.of(SHARD), Set.of(SHARD), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        new ExecutableCoverageMapCodec().write(new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
                new GeneratorProvenance("test", "test", "test", "17"),
                Map.of(TEST, new TestCoverage(Set.of("example.Foo"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE)),
                List.of(), List.of(), completeness, new MapStatistics(2, 1, 0, 0, 1, 0), CoverageMapLifecycleState.PUBLISHED, null), map);
        return new ExplicitPrSelectorFlow().selectExecutable(map.toFile(), repo.toFile(),
                ExecutableHeadTestInventory.atRevision(head, inventory), base, base, head, 20, triggers);
    }

    private Path repository() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("repo"));
        git(repo, "init", "-q"); git(repo, "config", "user.name", "Test"); git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "commit.gpgsign", "false"); git(repo, "config", "tag.gpgsign", "false");
        write(repo, "README.md", "test\n"); return repo;
    }
    private static void write(Path repo, String relative, String text) throws Exception {
        Path file = repo.resolve(relative); Files.createDirectories(file.getParent()); Files.writeString(file, text);
    }
    private static String commit(Path repo) throws Exception {
        git(repo, "add", "."); git(repo, "commit", "-qm", "fixture"); return git(repo, "rev-parse", "HEAD");
    }
    private static String git(Path repo, String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("git")); command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output); return output.trim();
    }
}
