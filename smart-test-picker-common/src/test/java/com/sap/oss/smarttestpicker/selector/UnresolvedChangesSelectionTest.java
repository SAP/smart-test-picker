// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Every changed input must be accounted for before accepting a selective decision. */
class UnresolvedChangesSelectionTest {
    @TempDir Path root;
    private static final ExecutableTestIdentity TAX = ExecutableTestIdentity.parse("gradle::test::example.TaxTest#direct");
    private static final ExecutableTestIdentity NESTED = ExecutableTestIdentity.parse("gradle::test::example.Owner$Nested#works");
    private static final Set<ExecutableTestIdentity> TESTS = Set.of(TAX, NESTED);
    private Path map;
    private String base;

    @ParameterizedTest
    @CsvSource({
            "src/test/java/example/Data.java, test source",
            "module/src/test/java/example/DataTest.java, test source",
            "src/main/resources/price.txt, resource",
            "module/src/main/resources/price.txt, resource",
            "src/test/resources/data.txt, resource",
            "module/src/test/resources/data.txt, resource",
            "src/main/resources/example/Fake.java, resource",
            "module/src/main/resources/example/Fake.java, resource",
            "module/src/test/resources/example/Fake.java, resource",
            "src/main/resources/src/main/java/example/Fake.java, resource",
            "module/src/test/resources/src/test/java/example/Owner.java, resource",
            "pom.xml, build",
            "module/pom.xml, build",
            "build.gradle, build",
            "settings.gradle.kts, build",
            "gradle.properties, build",
            "src/main/kotlin/example/Price.kt, source",
            "module/src/main/groovy/example/Price.groovy, source",
            "custom/input.dat, input",
            "custom/Tax.java, input",
            "notsrc/main/java/example/Tax.java, input"
    })
    void unresolvedPathRequiresFullSuiteWithItsCategoryAndDiagnostics(String path, String category) throws Exception {
        initialize();
        write(path, "changed input\n");
        String head = commit();
        var result = select(head, TESTS, List.of());
        assertFullSuite(result, path, category);
        assertEquals(Set.of(path), result.executableContext().orElseThrow().changedPaths());
        assertEquals(TESTS, result.executableContext().orElseThrow().headTests());
    }

    @ParameterizedTest
    @CsvSource({"a, z", "z, a"})
    void unresolvedPathOverridesSelectedTestInEitherDiffOrder(String productionModule, String helperModule) throws Exception {
        initialize();
        String production = productionModule + "/src/main/java/example/Tax.java";
        String helper = helperModule + "/src/test/java/example/Data.java";
        write(production, "class Tax { int changed; }\n");
        write(helper, "class Data { int changed; }\n");
        var result = select(commit(), TESTS, List.of());
        assertFullSuite(result, helper, "test source");
        assertEquals(Set.of(production, helper), result.executableContext().orElseThrow().changedPaths());
    }

    @Test void matchedTestSourceDoesNotAccountForAnotherHelper() throws Exception {
        initialize();
        write("src/test/java/example/Owner.java", "// changed nested assertion\n");
        String helper = "src/test/java/example/UnrelatedTest.java";
        write(helper, "// helper with a test-like filename but no runnable identity\n");
        assertFullSuite(select(commit(), TESTS, List.of()), helper, "test source");
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/test/java/example/Data.java", "src/main/resources/price.txt",
            "module/src/test/resources/input.txt"})
    void deletionIsNotIgnored(String path) throws Exception {
        initialize();
        write(path, "old input\n");
        base = commit();
        publish(TESTS);
        Files.delete(root.resolve(path));
        assertFullSuite(select(commit(), TESTS, List.of()), path, path.endsWith(".java") ? "test source" : "resource");
    }

    @ParameterizedTest
    @CsvSource({
            "src/main/java/example/Tax.java, custom/Tax.java",
            "custom/Tax.java, src/main/java/example/Tax.java",
            "src/main/resources/price.txt, custom/price.txt",
            "custom/price.txt, src/main/resources/price.txt",
            "src/test/java/example/Owner.java, src/test/java/example/Data.java",
            "src/test/java/example/Data.java, src/test/java/example/Owner.java"
    })
    void bothRenameSidesRemainVisibleAndUnsafe(String from, String to) throws Exception {
        initialize();
        Files.deleteIfExists(root.resolve(to));
        write(from, "original bytes retained by rename\n");
        base = commit();
        publish(TESTS);
        Files.createDirectories(root.resolve(to).getParent());
        git("mv", from, to);
        var result = select(commit(), TESTS, List.of());
        assertEquals("FULL_SUITE", result.output().orElseThrow().getStatus());
        assertEquals(Set.of(from, to), result.executableContext().orElseThrow().changedPaths());
        String reason = result.output().orElseThrow().getReason();
        assertTrue(reason.contains(from) || reason.contains(to), reason);
    }

    @Test void entireMapToHeadIntervalAndTriggerPrecedenceArePreserved() throws Exception {
        initialize();
        String resource = "src/main/resources/price.txt";
        write(resource, "2\n");
        String integration = commit();
        write("src/main/java/example/Tax.java", "class Tax { int changed; }\n");
        String head = commit();
        var flow = new ExplicitPrSelectorFlow();
        var inventory = ExecutableHeadTestInventory.atRevision(head, TESTS);
        var result = flow.selectExecutable(map.toFile(), root.toFile(), inventory, integration, integration, head, 20, List.of());
        assertFullSuite(result, resource, "resource");
        var triggered = flow.selectExecutable(map.toFile(), root.toFile(), inventory, integration, integration, head, 20, List.of(resource));
        assertTrue(triggered.output().orElseThrow().getReason().contains("full-suite trigger"));
        assertTrue(triggered.output().orElseThrow().getReason().contains(resource));
        assertEquals(Set.of(resource, "src/main/java/example/Tax.java"), triggered.executableContext().orElseThrow().changedPaths());
    }

    @Test void multipleUnresolvedInputsHaveADeterministicReason() throws Exception {
        initialize();
        write("z/input.dat", "z\n");
        write("a/input.dat", "a\n");
        String head = commit();
        var first = select(head, TESTS, List.of());
        assertFullSuite(first, "a/input.dat", "input");
        assertEquals(first.output().orElseThrow().getReason(), select(head, TESTS, List.of()).output().orElseThrow().getReason());
    }

    @Test void nonePreciseJavaAndNestedOnlyContainerRemainSelective() throws Exception {
        initialize();
        assertEquals("NONE", select(base, TESTS, List.of()).output().orElseThrow().getStatus());
        write("src/main/java/example/Tax.java", "class Tax { int changed; }\n");
        assertEquals(List.of(TAX.toString()), select(commit(), TESTS, List.of()).output().orElseThrow().getSelectedExecutableTests());
        git("checkout", "--detach", base);
        write("src/test/java/example/Owner.java", "// outer has only nested tests\n");
        assertEquals(List.of(NESTED.toString()), select(commit(), TESTS, List.of()).output().orElseThrow().getSelectedExecutableTests());
        git("checkout", "--detach", base);
        write("src/main/java/example/Uncovered.java", "class Uncovered {}\n");
        assertEquals("NONE", select(commit(), TESTS, List.of()).output().orElseThrow().getStatus());
    }

    @Test void deletedTestIsNeverReturnedAndUnresolvedInputDoesNotOverridePreflight() throws Exception {
        initialize();
        write("src/test/java/example/TaxTest.java", "// old test\n");
        base = commit();
        publish(TESTS);
        Files.delete(root.resolve("src/test/java/example/TaxTest.java"));
        String head = commit();
        var result = select(head, Set.of(NESTED), List.of());
        assertFalse(result.output().orElseThrow().getSelectedExecutableTests().contains(TAX.toString()));
        assertEquals(Set.of(NESTED), result.executableContext().orElseThrow().headTests());
        git("checkout", "--detach", base);
        write("pom.xml", "integration change\n");
        String integration = commit();
        var flow = new ExplicitPrSelectorFlow();
        var stale = flow.selectExecutable(map.toFile(), root.toFile(), ExecutableHeadTestInventory.atRevision(head, TESTS),
                integration, base, head, 20, List.of());
        assertEquals(ExplicitPrSelectionStatus.BASE_OUT_OF_DATE, stale.status());
        assertTrue(stale.output().isEmpty());
        var invalid = flow.selectExecutable(map.toFile(), root.toFile(), ExecutableHeadTestInventory.atRevision(base, TESTS),
                base, base, head, 20, List.of());
        assertEquals(ExplicitPrSelectionStatus.ERROR, invalid.status());
        assertTrue(invalid.output().isEmpty());
    }

    private void initialize() throws Exception {
        git("init", "-q"); git("config", "user.name", "Test"); git("config", "user.email", "test@example.invalid");
        git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false");
        write(".gitignore", "evidence/\n");
        write("src/main/java/example/Tax.java", "class Tax {}\n");
        base = commit();
        map = root.resolve("evidence/map.gz");
        Files.createDirectories(map.getParent());
        publish(TESTS);
    }

    private void publish(Set<ExecutableTestIdentity> tests) throws Exception {
        var shard = new ShardId("one");
        var coverage = new TestCoverage(Set.of("example.Tax"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
        // Keep this path-classification fixture independent of mandatory empty coverage.
        var unrelated = new TestCoverage(Set.of("example.Unrelated"), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
        var complete = new ExecutableCompleteness(tests, tests, Set.of(shard), Set.of(shard), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        new ExecutableCoverageMapCodec().write(new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
                new GeneratorProvenance("test", null, null, "17"), Map.of(TAX, coverage, NESTED, unrelated), List.of(), List.of(),
                complete, new MapStatistics(2, 2, 0, 0, 1, 0), CoverageMapLifecycleState.PUBLISHED, null), map);
    }

    private ExplicitPrSelectionResult select(String head, Set<ExecutableTestIdentity> tests, List<String> triggers) {
        return new ExplicitPrSelectorFlow().selectExecutable(map.toFile(), root.toFile(),
                ExecutableHeadTestInventory.atRevision(head, tests), base, base, head, 20, triggers);
    }
    private static void assertFullSuite(ExplicitPrSelectionResult result, String path, String category) {
        assertEquals(ExplicitPrSelectionStatus.SELECTION_RESULT, result.status(), result.reason());
        var output = result.output().orElseThrow();
        assertEquals("FULL_SUITE", output.getStatus(), output.getReason());
        assertTrue(output.getReason().contains(path), output.getReason());
        assertTrue(output.getReason().toLowerCase(Locale.ROOT).contains(category), output.getReason());
    }
    private void write(String name, String content) throws Exception {
        Path file = root.resolve(name); Files.createDirectories(file.getParent()); Files.writeString(file, content);
    }
    private String commit() throws Exception { git("add", "."); git("commit", "-qm", "fixture change"); return git("rev-parse", "HEAD"); }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output); return output.trim();
    }
}
