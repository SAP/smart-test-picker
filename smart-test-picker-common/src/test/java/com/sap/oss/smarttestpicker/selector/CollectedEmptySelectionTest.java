// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sap.oss.smarttestpicker.coverage.model.*;

class CollectedEmptySelectionTest
{
	private static final ExecutableTestIdentity DIRECT = test("gradle::a:test", "happy", "");
	private static final ExecutableTestIdentity EMPTY = test("gradle::a:test", "rejectsNull", "java.lang.String");
	private static final ExecutableTestIdentity OTHER = test("gradle::a:test", "unrelated", "");
	private static final TestCoverage NO_HITS = new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_EMPTY);

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void unionsEmptyCoverageWithDirectHitsWithoutSelectingUnrelatedMeasuredTests(String collector)
	{
		var map = map(collector, Map.of(DIRECT, covered("example.Service"), EMPTY, NO_HITS,
				OTHER, covered("example.Other")), List.of(), List.of());
		var before = map.tests();
		assertSelection(select(map, Set.of("example.Service"), map.tests().keySet(), Set.of()), "SELECTED", DIRECT, EMPTY);
		assertEquals(before, map.tests(), "Selection must not reclassify collected coverage");
		assertEquals(NO_HITS, map.tests().get(EMPTY));
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void selectsEmptyCoverageEvenWithoutAnyDirectHit(String collector)
	{
		var map = map(collector, Map.of(EMPTY, NO_HITS, OTHER, covered("example.Other")), List.of(), List.of());
		assertSelection(select(map, Set.of("example.Unknown"), map.tests().keySet(), Set.of()), "SELECTED", EMPTY);
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void unchangedCodeStaysNone(String collector)
	{
		var map = map(collector, Map.of(EMPTY, NO_HITS, OTHER, covered("example.Other")), List.of(), List.of());
		assertSelection(select(map, Set.of(), map.tests().keySet(), Set.of()), "NONE");
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void testOnlyChangesDoNotSelectUnchangedEmptyTests(String collector)
	{
		var changed = new ExecutableTestIdentity(OTHER.target(), new TestIdentity("example.ChangedTest", "works"));
		var map = map(collector, Map.of(EMPTY, NO_HITS, changed, NO_HITS), List.of(), List.of());
		assertSelection(select(map, Set.of(), map.tests().keySet(), Set.of("example.ChangedTest")), "SELECTED", changed);
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void excludesDeletedEmptyOccurrencesAndKeepsTargetAndSignature(String collector)
	{
		var otherTarget = test("gradle::b:test", "rejectsNull", "java.lang.String");
		var overload = test("gradle::a:test", "rejectsNull", "int");
		var deletedTarget = test("gradle::deleted:test", "rejectsNull", "java.lang.String");
		var deletedMethod = test("gradle::a:test", "deleted", "");
		var map = map(collector, Map.of(EMPTY, NO_HITS, otherTarget, NO_HITS, overload, NO_HITS,
				deletedTarget, NO_HITS, deletedMethod, NO_HITS), List.of(), List.of());
		assertSelection(select(map, Set.of("example.Service"), Set.of(EMPTY, otherTarget, overload), Set.of()),
				"SELECTED", EMPTY, otherTarget, overload);
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void newAndUnmappedReasonsRemainMandatoryWithOrWithoutProductionChanges(String collector)
	{
		var fresh = test("gradle::new:test", "newTest", "");
		var failed = test("gradle::a:test", "failed", "");
		var map = map(collector, Map.of(EMPTY, NO_HITS), List.of(new ExecutableUnmappedTest(failed, UnmappedReason.FAILED)), List.of());
		var head = Set.of(EMPTY, fresh, failed);
		assertSelection(select(map, Set.of(), head, Set.of()), "SELECTED", fresh, failed);
		var output = select(map, Set.of("example.Service"), head, Set.of());
		assertSelection(output, "SELECTED", EMPTY, fresh, failed);
		assertEquals(Map.of(failed.toString(), "FAILED"), output.getUnmappedTests());
	}

	@ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
	void missingSetupContainerStillRequiresFullSuite(String collector)
	{
		var scope = new SetupScope("missing", SetupScopeType.CONTAINER, Set.of("example.Service"),
				Set.of(new TestContainer("example.AbsentTest")), EMPTY.target());
		var map = map(collector, Map.of(EMPTY, NO_HITS), List.of(), List.of(scope));
		var output = select(map, Set.of("example.Service"), Set.of(EMPTY), Set.of());
		assertSelection(output, "FULL_SUITE");
		assertEquals("Setup scope missing references absent head container gradle::a:test::example.AbsentTest", output.getReason());
	}

	private static SelectionOutput select(ExecutableCoverageMap map, Set<String> changed, Set<ExecutableTestIdentity> head,
			Set<String> changedTests)
	{
		return new SchemaTestSelector().selectExecutable(new ExecutableSelectionContext(map, "head", head, changed, Set.of(), changedTests));
	}

	private static void assertSelection(SelectionOutput output, String status, ExecutableTestIdentity... expected)
	{
		assertEquals(status, output.getStatus());
		assertEquals(java.util.Arrays.stream(expected).sorted().map(Object::toString).toList(), output.getSelectedExecutableTests());
	}

	private static TestCoverage covered(String name) {
		return new TestCoverage(Set.of(name), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
	}

	private static ExecutableTestIdentity test(String target, String method, String parameters) {
		return new ExecutableTestIdentity(ExecutionTarget.parse(target), new TestIdentity("example.ServiceTest", method, parameters));
	}

	private static ExecutableCoverageMap map(String collector, Map<ExecutableTestIdentity, TestCoverage> tests,
			List<ExecutableUnmappedTest> unmapped, List<SetupScope> scopes)
	{
		var expected = new TreeSet<>(tests.keySet());
		unmapped.forEach(entry -> expected.add(entry.test()));
		var completeness = new ExecutableCompleteness(expected, expected, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		return new ExecutableCoverageMap(3, new CoverageMapRevision("base"), Instant.EPOCH,
				new GeneratorProvenance("test", collector, collector.equals("JACOCO") ? "0.8.13" : null, "17"),
				tests, unmapped, scopes, completeness, null, CoverageMapLifecycleState.PUBLISHED, null);
	}
}
