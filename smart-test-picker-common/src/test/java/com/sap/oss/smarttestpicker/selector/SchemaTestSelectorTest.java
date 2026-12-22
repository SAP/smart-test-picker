// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapLifecycleState;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.SetupScope;
import com.sap.oss.smarttestpicker.coverage.model.SetupScopeType;
import com.sap.oss.smarttestpicker.coverage.model.TestContainer;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedReason;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest;

class SchemaTestSelectorTest
{
	private static final SchemaTestSelector SELECTOR = new SchemaTestSelector();
	private static final TestIdentity A = test("com.example.ATest", "a");
	private static final TestIdentity B = test("com.example.BTest", "b");
	private static final TestIdentity C = test("com.example.CTest", "c");

	@Test void selectsExactClassEdgesForPassAndFailWithDeterministicDeduplication()
	{
		Map<TestIdentity, TestCoverage> tests = Map.of(
				B, coverage(TestOutcome.FAIL, "com.example.Service", "com.example.Other"),
				A, coverage(TestOutcome.PASS, "com.example.Service"),
				C, coverage(TestOutcome.PASS, "com.example.ServiceExtra"));
		SelectionOutput output = select(map(tests, List.of(), List.of()), Set.of("com.example.Service"), Set.of(A, B, C));
		assertOutput(output, "SELECTED", List.of(A.toString(), B.toString()));
	}

	@Test void collectedEmptyIsMandatoryForProductionChangesButNotAnEmptyDiff()
	{
		ExecutableCoverageMap map = map(Map.of(A, empty()), List.of(), List.of());
		assertOutput(select(map, Set.of("com.example.Service"), Set.of(A)), "SELECTED", List.of(A.toString()));
		assertOutput(select(map, Set.of("com.example.Unknown"), Set.of(A)), "SELECTED", List.of(A.toString()));
		assertOutput(select(map, Set.of(), Set.of(A)), "NONE", List.of());
	}

	@ParameterizedTest(name = "{0} changes, {1} covered: selected={2}")
	@CsvSource({
			"example.Price, example.Price, true",
			"example.Price, example.Price$Rule, true",
			"example.Price, example.Price$Rule$Discount, true",
			"example.Price, example.Price$1, true",
			"example.Price, example.Price$1Local, true",
			"example.Price, example.PriceCalculator, false",
			"example.Price, example.PriceExtra$Rule, false",
			"example.Price, other.Price$Rule, false",
			"example.Price, example.Price.Rule, false",
			"example.Price$Rule, example.Price$Rule, true",
			"example.Price$Rule, example.Price$Rule$Discount, true",
			"example.Price$Rule, example.Price$Rules, false",
			"example.Price$Rule, example.Price$Other, false",
			"example.Price$Rule, example.Price, false",
			"example.Price$Rule, example.Price$RuleBook$Discount, false",
			"example.Price$Rule, other.Price$Rule$Discount, false",
			"example.$Price, example.$Price$Rule, true",
			"example.Price$$Rule, example.Price$$Rule$Discount, true",
			"example$prices.Price, example$prices.Price$Rule, true",
			"example, example$prices.Price$Rule, false",
			"example.Price, example.Price$rules.Other, false"
	})
	void matchesProductionNamesAtClassSegmentDollarBoundaries(String changed, String covered, boolean matches)
	{
		String expectedStatus = matches ? "SELECTED" : "NONE";
		List<String> expectedTests = matches ? List.of(A.toString()) : List.of();
		ExecutableCoverageMap direct = map(Map.of(A, coverage(TestOutcome.PASS, covered)), List.of(), List.of());
		SelectionOutput directOutput = select(direct, Set.of(changed), Set.of(A));
		assertOutput(directOutput, expectedStatus, expectedTests);
		assertEquals(List.of(changed), directOutput.getChangedClasses());
		assertEquals(Set.of(covered), direct.tests().get(executable(A)).coveredClasses());

		ExecutableCoverageMap setup = map(Map.of(A, coverage(TestOutcome.PASS, "unrelated.Production")), List.of(),
				List.of(scope("setup", SetupScopeType.CONTAINER, covered, A.className())));
		SelectionOutput setupOutput = select(setup, Set.of(changed), Set.of(A));
		assertOutput(setupOutput, expectedStatus, expectedTests);
		assertEquals(List.of(changed), setupOutput.getChangedClasses());
		assertEquals(Set.of(covered), setup.setupScopes().get(0).coveredClasses());
	}

	@Test void nestedProductionSetupSelectsOnlyAffectedContainersAndDeduplicatesDirectCoverage()
	{
		ExecutableCoverageMap map = map(Map.of(A, coverage(TestOutcome.PASS, "example.Price$Rule"),
				B, coverage(TestOutcome.PASS, "unrelated.Production"), C, coverage(TestOutcome.PASS, "unrelated.Production")),
				List.of(), List.of(
						scope("price", SetupScopeType.CONTAINER, "example.Price$Rule", A.className(), B.className()),
						scope("unrelated", SetupScopeType.CONTAINER, "example.PriceExtra$Rule", C.className())));
		assertOutput(select(map, Set.of("example.Price"), Set.of(A, B, C)),
				"SELECTED", List.of(A.toString(), B.toString()));
	}

	@Test void nestedProductionSetupPreservesMissingContainerFallback()
	{
		ExecutableCoverageMap map = map(Map.of(A, coverage(TestOutcome.PASS, "example.Price$Rule")), List.of(),
				List.of(scope("missing", SetupScopeType.CONTAINER, "example.Price$Rule", "example.MissingTest")));
		SelectionOutput output = select(map, Set.of("example.Price"), Set.of(A));
		assertOutput(output, "FULL_SUITE", List.of());
		assertEquals("Setup scope missing references absent head container maven:module::example.MissingTest", output.getReason());
	}

	@Test void methodCoverageDoesNotCreateAnEdge()
	{
		TestCoverage methodOnlyForAnotherClass = new TestCoverage(Set.of("com.example.Other"),
				Set.of(new com.sap.oss.smarttestpicker.coverage.model.MethodIdentity(
						"com.example.Service", "work", "()V")), TestOutcome.PASS,
				CollectionStatus.COLLECTED_WITH_COVERAGE);
		assertOutput(select(map(Map.of(A, methodOnlyForAnotherClass), List.of(), List.of()),
				Set.of("com.example.Service"), Set.of(A)), "NONE", List.of());
	}

	@Test void setupExpansionIsExactBoundedSupportsAllTypesAndDeduplicates()
	{
		TestIdentity nested = test("com.example.OuterTest$Nested", "case");
		TestIdentity parent = test("com.example.OuterTest", "parent");
		List<SetupScope> scopes = List.of(
				scope("container", SetupScopeType.CONTAINER, "com.example.Config", "com.example.ATest", "com.example.BTest"),
				scope("nested", SetupScopeType.NESTED_CONTAINER, "com.example.Config", "com.example.OuterTest$Nested"),
				scope("reserved", SetupScopeType.SHARED_CONTEXT, "com.example.Config", "com.example.ATest"),
				scope("irrelevant", SetupScopeType.FRAMEWORK_SETUP, "com.example.Other", "com.example.OuterTest"));
		ExecutableCoverageMap map = map(Map.of(A, coverage(TestOutcome.PASS, "com.example.Config"), B, empty()), List.of(), scopes);
		SelectionOutput output = select(map, Set.of("com.example.Config"), Set.of(parent, nested, A, B));
		assertOutput(output, "SELECTED", List.of(A.toString(), B.toString(), nested.toString()));
	}

	@Test void setupCanSelectUnmappedNewChangedAndCollectedEmptyHeadTests()
	{
		TestIdentity unmapped = test("com.example.ScopeTest", "unmapped");
		TestIdentity fresh = test("com.example.ScopeTest", "new");
		TestIdentity changed = test("com.example.ScopeTest", "changed");
		ExecutableCoverageMap map = map(Map.of(A, empty()), List.of(unmapped(unmapped, UnmappedReason.FAILED)),
				List.of(scope("s", SetupScopeType.INHERITED_SETUP, "com.example.Config", "com.example.ScopeTest")));
		SelectionOutput output = SELECTOR.selectExecutable(context(map, Set.of("com.example.Config"), Set.of(A, unmapped, fresh, changed),
				Set.of(fresh), Set.of(), Set.of(changed)));
		assertOutput(output, "SELECTED", List.of(A.toString(), changed.toString(), fresh.toString(), unmapped.toString()));
	}

	@Test void absentAffectedContainerFailsOpenWithoutPartialSelection()
	{
		ExecutableCoverageMap map = map(Map.of(A, coverage(TestOutcome.PASS, "com.example.Config")), List.of(),
				List.of(scope("bad", SetupScopeType.CONTAINER, "com.example.Config", "com.example.MissingTest")));
		assertOutput(select(map, Set.of("com.example.Config"), Set.of(A)), "FULL_SUITE", List.of());
	}

	@Test void everyUnmappedReasonIsAlwaysSelectedAtHeadAndDeletedOtherwise()
	{
		for (UnmappedReason reason : UnmappedReason.values())
		{
			TestIdentity identity = test("com.example." + reason + "Test", "case");
			ExecutableCoverageMap map = map(Map.of(), List.of(unmapped(identity, reason)), List.of());
			SelectionOutput selected = select(map, Set.of(), Set.of(identity));
			assertOutput(selected, "SELECTED", List.of(identity.toString()));
			assertEquals(reason.name(), selected.getUnmappedTests().get(executable(identity).toString()));
			assertOutput(SELECTOR.selectExecutable(context(map, Set.of(), Set.of(), Set.of(), Set.of(identity), Set.of())), "NONE", List.of());
		}
	}

	@Test void unionsNewChangedAndExcludesDeletedIncludingRenameAndMappedHeadIntersection()
	{
		TestIdentity old = test("com.example.OldTest", "case");
		TestIdentity fresh = test("com.example.NewTest", "case");
		TestIdentity overloaded = new TestIdentity("com.example.NewTest", "case", "java.lang.String");
		TestIdentity parameterized = new TestIdentity("com.example.ParamTest", "declared", "int");
		ExecutableCoverageMap map = map(Map.of(old, coverage(TestOutcome.PASS, "com.example.Service")), List.of(), List.of());
		SelectionOutput output = SELECTOR.selectExecutable(context(map, Set.of("com.example.Service"), Set.of(fresh, overloaded, parameterized),
				Set.of(fresh, overloaded), Set.of(old), Set.of(parameterized)));
		assertOutput(output, "SELECTED", List.of(fresh.toString(), overloaded.toString(), parameterized.toString()));
	}

	@Test void newOnlyAndChangedOnlyAreSelectedAndSafeEmptyIsNone()
	{
		ExecutableCoverageMap empty = map(Map.of(), List.of(), List.of());
		assertOutput(SELECTOR.selectExecutable(context(empty, Set.of(), Set.of(A), Set.of(A), Set.of(), Set.of())), "SELECTED", List.of(A.toString()));
		assertOutput(SELECTOR.selectExecutable(context(empty, Set.of(), Set.of(B), Set.of(), Set.of(), Set.of(B))), "SELECTED", List.of(B.toString()));
		assertOutput(select(empty, Set.of(), Set.of()), "NONE", List.of());
	}

	@Test void unsafeIngressPreservesExplicitFullSuiteReason() {
		assertOutput(SchemaTestSelector.executableFullSuite("unsafe ingress"), "FULL_SUITE", List.of());
		assertEquals("unsafe ingress", SchemaTestSelector.executableFullSuite("unsafe ingress").getReason());
	}

	private static SelectionOutput select(ExecutableCoverageMap map, Set<String> changed, Set<TestIdentity> head)
	{
		return SELECTOR.selectExecutable(context(map, changed, head, Set.of(), Set.of(), Set.of()));
	}

	private static ExecutableSelectionContext context(ExecutableCoverageMap map, Set<String> changed, Set<TestIdentity> head,
			Set<TestIdentity> added, Set<TestIdentity> deleted, Set<TestIdentity> modified) {
		var expected = new java.util.TreeSet<>(head);
		expected.removeAll(added); expected.addAll(deleted);
		expected.addAll(map.tests().keySet().stream().map(id -> id.test()).toList());
		map.unmapped().forEach(entry -> expected.add(entry.test().test()));
		var owned = expected.stream().map(SchemaTestSelectorTest::executable).collect(java.util.stream.Collectors.toSet());
		var complete = new com.sap.oss.smarttestpicker.coverage.model.ExecutableCompleteness(
				owned, owned, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
		var baseline = new ExecutableCoverageMap(3, map.revision(), map.generatedAt(), map.generator(),
				map.tests(), map.unmapped(), map.setupScopes(), complete, map.statistics(), map.lifecycleState(), null);
		return new ExecutableSelectionContext(baseline, "head", head.stream().map(SchemaTestSelectorTest::executable)
				.collect(java.util.stream.Collectors.toSet()), changed, Set.of(),
				modified.stream().map(TestIdentity::className).collect(java.util.stream.Collectors.toSet()));
	}

	private static ExecutableCoverageMap map(Map<TestIdentity, TestCoverage> tests, List<ExecutableUnmappedTest> unmapped, List<SetupScope> scopes) {
		var mapped = new java.util.TreeMap<com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity, TestCoverage>();
		tests.forEach((test, coverage) -> mapped.put(executable(test), coverage));
		return new ExecutableCoverageMap(3, new CoverageMapRevision("revision"), Instant.EPOCH, null, mapped, unmapped, scopes,
				null, null, CoverageMapLifecycleState.PUBLISHED, null);
	}

	private static com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity executable(TestIdentity test) {
		return new com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity(
				com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget.parse("maven:module"), test);
	}

	private static ExecutableUnmappedTest unmapped(TestIdentity test, UnmappedReason reason) {
		return new ExecutableUnmappedTest(executable(test), reason);
	}

	private static TestCoverage coverage(TestOutcome outcome, String... classes)
	{
		return new TestCoverage(Set.of(classes), Set.of(), outcome, CollectionStatus.COLLECTED_WITH_COVERAGE);
	}

	private static TestCoverage empty()
	{
		return new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_EMPTY);
	}

	private static SetupScope scope(String id, SetupScopeType type, String coveredClass, String... containers)
	{
		Set<TestContainer> affected = java.util.Arrays.stream(containers).map(TestContainer::new).collect(java.util.stream.Collectors.toSet());
		return new SetupScope(id, type, Set.of(coveredClass), affected,
				com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget.parse("maven:module"));
	}

	private static TestIdentity test(String className, String method) { return new TestIdentity(className, method); }
	private static void assertOutput(SelectionOutput output, String status, List<String> selected)
	{
		assertEquals(status, output.getStatus());
		assertEquals(selected, output.getSelectedTests());
		assertEquals(selected.stream().map(value -> "maven:module::" + value).toList(), output.getSelectedExecutableTests());
	}
}
