// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.sap.oss.smarttestpicker.coverage.ExecutableTestSharder;
import com.sap.oss.smarttestpicker.coverage.model.*;

class OverloadSelectionTest {
    private static final String CLASS = Fixture.class.getName();
    private static final TestIdentity INT = new TestIdentity(CLASS, "check", "int");
    private static final TestIdentity STRING = new TestIdentity(CLASS, "check", "java.lang.String");
    private static final TestIdentity ZERO = new TestIdentity(CLASS, "check");
    private static final TestIdentity OTHER = new TestIdentity(CLASS, "unrelated");

    @Test void discoveryRetainsAllDeclaredSignatures() throws Exception {
        var classpath = Arrays.stream(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
                .map(Path::of).filter(path -> !path.getFileName().toString().startsWith("junit-platform-launcher-")).toList();
        Path classes = Path.of(Fixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var discovered = new JUnitHeadTestInventoryGenerator().generate(classpath, List.of(classes));
        assertEquals(Set.of(INT, STRING, ZERO, OTHER), discovered.runnableTests().stream()
                .filter(test -> test.className().equals(CLASS)).collect(java.util.stream.Collectors.toSet()));
    }

    @ParameterizedTest @CsvSource({"A,group", "B,group", "A+B,group", "C,other", "none,none"})
    void selectsTheSmallestExecutableGroup(String changed, String expected) {
        for (String target : List.of("gradle::test", "maven:module-a@surefire@one", "maven:module-a@failsafe@two")) {
            var mapped = mapped(target); var map = map(mapped, List.of());
            Set<String> changes = changed.equals("none") ? Set.of() : new TreeSet<>(Arrays.asList(changed.split("\\+")));
            var output = select(map, mapped.keySet(), changes);
            var selected = expected.equals("group") ? Set.of(id(target, INT), id(target, STRING), id(target, ZERO))
                    : expected.equals("other") ? Set.of(id(target, OTHER)) : Set.<ExecutableTestIdentity>of();
            assertSelection(output, selected);
            assertEquals(mapped, map.tests(), "Grouping does not invent or merge coverage");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"new", "FAILED", "COLLECTION_FAILED", "COLLECTED_EMPTY"})
    void mandatoryIdentityRetainsItsReasonAndBringsEffectiveSiblings(String reason) {
        String target = "gradle::test"; var mapped = mapped(target); var head = Set.copyOf(mapped.keySet());
        var first = id(target, INT); List<ExecutableUnmappedTest> unmapped = List.of();
        if (reason.equals("COLLECTED_EMPTY")) mapped.put(first,
                new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_EMPTY));
        else { mapped.remove(first); if (!reason.equals("new")) unmapped = List.of(new ExecutableUnmappedTest(first, UnmappedReason.valueOf(reason))); }
        var output = select(map(mapped, unmapped), head, reason.equals("COLLECTED_EMPTY") ? Set.of("changed.Other") : Set.of());
        assertSelection(output, Set.of(first, id(target, STRING), id(target, ZERO)));
        assertEquals(unmapped.isEmpty() ? Map.of() : Map.of(first.toString(), reason), output.getUnmappedTests());
    }

    @Test void respectsExactClassNestedClassAndExecutionTargetBoundaries() {
        String target = "maven:module-a@surefire@one"; var mapped = mapped(target);
        for (String otherTarget : List.of("maven:module-b@surefire@one", "maven:module-a@failsafe@two", "gradle::other"))
            for (TestIdentity test : List.of(INT, STRING, ZERO)) mapped.put(id(otherTarget, test), coverage("unrelated.Production"));
        for (String otherClass : List.of(CLASS + "$Nested", CLASS + "Other"))
            for (String parameters : List.of("", "int", "java.lang.String"))
                mapped.put(id(target, new TestIdentity(otherClass, "check", parameters)), coverage("unrelated.Production"));
        assertSelection(select(map(mapped, List.of()), mapped.keySet(), Set.of("A")),
                Set.of(id(target, INT), id(target, STRING), id(target, ZERO)));
    }

    @ParameterizedTest @ValueSource(strings = {"deleted", "excluded by effective filters"})
    void doesNotResurrectHistoricalSiblings(String cause) {
        String target = "gradle::test"; var mapped = mapped(target);
        assertSelection(select(map(mapped, List.of()), Set.of(id(target, INT), id(target, OTHER)), Set.of("A")),
                Set.of(id(target, INT)));
        assertEquals(4, mapped.size(), cause + " must be decided by head inventory, not the historical map");
    }

    @Test void groupingIsDeterministicAndAnAlreadyCompleteGroupIsUnchanged() {
        String target = "gradle::test"; var mapped = mapped(target); var map = map(mapped, List.of());
        var one = select(map, mapped.keySet(), Set.of("A"));
        var complete = select(map, mapped.keySet(), Set.of("A", "B", "D"));
        assertEquals(complete.getSelectedExecutableTests(), one.getSelectedExecutableTests());
        List<ExecutableTestIdentity> shuffled = new ArrayList<>(mapped.keySet()); Collections.reverse(shuffled);
        assertEquals(one.getSelectedExecutableTests(), select(map, new LinkedHashSet<>(shuffled), Set.of("A")).getSelectedExecutableTests());
        assertEquals(3, new HashSet<>(one.getSelectedExecutableTests()).size());
        assertEquals(one.getSelectedExecutableTests().stream().sorted().toList(), one.getSelectedExecutableTests());
    }

    @Test void shardingKeepsEveryOverloadTogether() {
        var mapped = mapped("gradle::test"); var selected = select(map(mapped, List.of()), mapped.keySet(), Set.of("A"));
        var tests = selected.getSelectedExecutableTests().stream().map(ExecutableTestIdentity::parse).collect(java.util.stream.Collectors.toSet());
        var plan = ExecutableTestSharder.shard(new ExecutableTestInventory(new CoverageMapRevision("head"), tests), 4);
        assertEquals(1, plan.assignments().values().stream().filter(group -> !group.isEmpty()).count());
        assertEquals(Set.of(id("gradle::test", INT), id("gradle::test", STRING), id("gradle::test", ZERO)), tests);
    }

    @Test void externalPartialAssignmentRemainsInvalidAndFullGroupRemainsValid() {
        var failure = assertThrows(IllegalArgumentException.class, () -> MethodNameAssignment.requireCompleteOverloads(
                "gradle::test", Set.of(INT), Set.of(INT, STRING, ZERO, OTHER)));
        assertTrue(failure.getMessage().contains(STRING.toString())); assertTrue(failure.getMessage().contains(ZERO.toString()));
        assertDoesNotThrow(() -> MethodNameAssignment.requireCompleteOverloads("gradle::test", Set.of(INT, STRING, ZERO), Set.of(INT, STRING, ZERO, OTHER)));
    }

    @Test void targetsWithoutARepositoryMethodNameRunnerRetainExactSelection() {
        var mapped = mapped("ant:sample");
        assertSelection(select(map(mapped, List.of()), mapped.keySet(), Set.of("A")), Set.of(id("ant:sample", INT)));
    }

    private static TreeMap<ExecutableTestIdentity, TestCoverage> mapped(String target) {
        var result = new TreeMap<ExecutableTestIdentity, TestCoverage>();
        result.put(id(target, INT), coverage("A")); result.put(id(target, STRING), coverage("B"));
        result.put(id(target, ZERO), coverage("D")); result.put(id(target, OTHER), coverage("C")); return result;
    }
    private static TestCoverage coverage(String name) {
        if (!name.contains(".")) name = "example." + name;
        return new TestCoverage(Set.of(name), Set.of(new MethodIdentity(name, "value", "()I")), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
    }
    private static ExecutableTestIdentity id(String target, TestIdentity test) { return new ExecutableTestIdentity(ExecutionTarget.parse(target), test); }
    private static ExecutableCoverageMap map(Map<ExecutableTestIdentity, TestCoverage> tests, List<ExecutableUnmappedTest> unmapped) {
        var expected = new TreeSet<>(tests.keySet()); unmapped.forEach(entry -> expected.add(entry.test()));
        var completeness = new ExecutableCompleteness(expected, expected, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        return new ExecutableCoverageMap(3, new CoverageMapRevision("base"), Instant.EPOCH,
                new GeneratorProvenance("test", "ASM", null, "17"), tests, unmapped, List.of(), completeness, null, CoverageMapLifecycleState.PUBLISHED, null);
    }
    private static SelectionOutput select(ExecutableCoverageMap map, Set<ExecutableTestIdentity> head, Set<String> changes) {
        Set<String> classes = changes.stream().map(name -> name.contains(".") ? name : "example." + name)
                .collect(java.util.stream.Collectors.toSet());
        return new SchemaTestSelector().selectExecutable(new ExecutableSelectionContext(map, "head", head, classes, Set.of(), Set.of()));
    }
    private static void assertSelection(SelectionOutput output, Set<ExecutableTestIdentity> expected) {
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", output.getStatus());
        assertEquals(expected.stream().sorted().map(Object::toString).toList(), output.getSelectedExecutableTests());
    }
    @Disabled("Discovered programmatically, never executed by the module suite")
    static class Fixture {
        @ParameterizedTest @ValueSource(ints = 1) void check(int value) { }
        @ParameterizedTest @ValueSource(strings = "x") void check(String value) { }
        @Test void check() { }
        @Test void unrelated() { }
    }
}
