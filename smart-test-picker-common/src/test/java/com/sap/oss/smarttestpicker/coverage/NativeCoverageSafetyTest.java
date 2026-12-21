// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.coverage;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCollectionSummary;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCollectionExpectation;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCompleteness;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageFragment;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapLifecycleState;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMapRevision;
import com.sap.oss.smarttestpicker.coverage.model.GeneratorProvenance;
import com.sap.oss.smarttestpicker.coverage.model.MapStatistics;
import com.sap.oss.smarttestpicker.coverage.model.MethodCoverageReference;
import com.sap.oss.smarttestpicker.coverage.model.MethodIdentity;
import com.sap.oss.smarttestpicker.coverage.model.SetupScope;
import com.sap.oss.smarttestpicker.coverage.model.SetupScopeType;
import com.sap.oss.smarttestpicker.coverage.model.ShardId;
import com.sap.oss.smarttestpicker.coverage.model.TestContainer;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestInventory;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedReason;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableUnmappedTest;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.validation.CoverageMapValidationException;
import com.sap.oss.smarttestpicker.coverage.validation.ExecutableCoverageMapValidator;
import com.sap.oss.smarttestpicker.coverage.validation.ValidationCategory;
import com.sap.oss.smarttestpicker.coverage.validation.ValidationCode;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeCoverageSafetyTest
{
	private static final ExecutableTestIdentity FOO = ExecutableTestIdentity.parse("maven:module::com.foo.FooTest#a");
	private static final ExecutableTestIdentity BAR = ExecutableTestIdentity.parse("maven:module::com.foo.BarTest#b");
	private static final ExecutableTestIdentity BAZ = ExecutableTestIdentity.parse("maven:module::com.foo.OuterTest$Inner#nestedTest");

	@Test void contractVersionsHaveOneCoreAuthority()
	{
		assertEquals(3, CoverageMapContract.SCHEMA_VERSION);
		assertEquals(1, ExecutionPlanContract.VERSION);
	}

	@Test void testIdentityUsesFqnAndBinaryNestedName()
	{
		assertEquals("com.foo.OuterTest$Inner#nestedTest", BAZ.test().toString());
		assertThrows(IllegalArgumentException.class, () -> TestIdentity.parse("FooTest#test"));
	}

	@Test void methodIdentityValidatesParsesSortsAndKeepsOverloadsDistinct()
	{
		MethodIdentity noArgs = method("com.foo.Service#doIt()V");
		MethodIdentity stringArg = method("com.foo.Service#doIt(Ljava/lang/String;)V");
		assertEquals("com.foo.Service#doIt()V", noArgs.toString());
		assertEquals(2, new java.util.TreeSet<>(Set.of(noArgs, stringArg)).size());
		assertEquals(method("com.foo.Type#<init>(Ljava/lang/String;)V"),
				new MethodIdentity("com.foo.Type", "<init>", "(Ljava/lang/String;)V"));
		assertEquals(method("com.foo.Type#<clinit>()V"), new MethodIdentity("com.foo.Type", "<clinit>", "()V"));
		for (String malformed : List.of("com.foo.Service#doIt", "com.foo.Service#doIt(V)V",
				"com.foo.Service#doIt(Ljava.lang.String;)V", "com.foo.Service#bad/name()V"))
			assertThrows(IllegalArgumentException.class, () -> MethodIdentity.parse(malformed));
	}

	@Test void testIdentityLosslesslySupportsJvmAndKotlinMethodNames()
	{
		List<String> names = List.of(
				"testSomething",
				"Register reflection hints for Kotlin data class",
				"multiple  spaces",
				"punctuation!?+-=():,'\"@%^&*|~`{}<>",
				"foo#bar");
		for (String name : names)
		{
			TestIdentity identity = new TestIdentity("com.foo.MyTests", name);
			assertEquals(identity, TestIdentity.parse(identity.toString()));
			assertEquals(identity.hashCode(), TestIdentity.parse(identity.toString()).hashCode());
		}

		TestIdentity springCore = TestIdentity.parse("org.springframework.aot.hint.BindingReflectionHintsRegistrarKotlinTests#Register reflection hints for Kotlin data class");
		assertEquals("Register reflection hints for Kotlin data class", springCore.methodName());
		assertEquals(2, Set.of(new TestIdentity("com.foo.MyTests", "foo bar"),
				new TestIdentity("com.foo.MyTests", "foo_bar")).size());
		assertThrows(IllegalArgumentException.class, () -> new TestIdentity("com.foo.MyTests", ""));
		assertThrows(IllegalArgumentException.class, () -> new TestIdentity("com.foo.MyTests", "line\nbreak"));
		for (String name : List.of("has.dot", "has;semicolon", "has[bracket", "has/slash"))
			assertEquals(name, TestIdentity.parse(new TestIdentity("com.foo.MyTests", name).toString()).methodName());
	}

	@Test void extendedTestIdentitiesRoundTripThroughFragmentAndCoverageMap()
	{
		TestIdentity kotlin = new TestIdentity("com.foo.MyTests", "Register reflection hints for Kotlin data class");
		TestIdentity punctuation = new TestIdentity("com.foo.OuterTests$Nested", "foo#bar !?");
		Map<ExecutableTestIdentity, TestCoverage> tests = Map.of(executable(kotlin), covered("com.foo.Service"),
				executable(punctuation), covered("com.foo.Other"));

		ExecutableCoverageFragment fragment = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("abc123"),
				new ShardId("0"), tests, List.of(), List.of(), true);
		ExecutableCoverageFragment decodedFragment = new ExecutableCoverageFragmentCodec().deserialize(
				new ExecutableCoverageFragmentCodec().serialize(fragment));
		assertEquals(tests, decodedFragment.tests());

		ExecutableCoverageMap original = map(tests, List.of(), List.of());
		SmallMapCodec codec = new SmallMapCodec();
		byte[] serialized = codec.serialize(original);
		ExecutableCoverageMap decodedMap = codec.deserialize(serialized);
		assertEquals(tests, decodedMap.tests());
		assertArrayEquals(serialized, codec.serialize(decodedMap));
	}

	@Test void constructedMapIsImmutable()
	{
		Map<ExecutableTestIdentity, TestCoverage> mutable = new HashMap<>(); mutable.put(FOO, covered("com.foo.Service"));
		ExecutableCoverageMap map = map(mutable, List.of(), List.of()); mutable.clear();
		assertEquals(1, map.tests().size()); assertThrows(UnsupportedOperationException.class, () -> map.tests().clear());
	}

	@Test void deterministicSerializationRoundTripAndChecksum()
	{
		SmallMapCodec codec = new SmallMapCodec(); ExecutableCoverageMap first = sampleMap();
		byte[] one = codec.serialize(first); byte[] two = codec.serialize(first);
		assertArrayEquals(one, two);
		assertEquals(checksum(one), checksum(two));
		ExecutableCoverageMap decoded = codec.deserialize(one);
		assertArrayEquals(one, codec.serialize(decoded));
		assertEquals(first.tests(), decoded.tests());
		JsonObject json = JsonParser.parseString(plain(one)).getAsJsonObject();
		assertEquals(List.of(FOO.toString()), new ArrayList<>(json.getAsJsonObject("tests").keySet()));
	}

	@Test void candidateWithoutIndependentInventoryRoundTripsButIsNotPublishable()
	{
		ExecutableCoverageMap published = sampleMap();
		ExecutableCoverageMap candidate = new ExecutableCoverageMap(published.schemaVersion(), published.revision(), published.generatedAt(),
				published.generator(), published.tests(), published.unmapped(), published.setupScopes(), null,
				published.statistics(), CoverageMapLifecycleState.CANDIDATE, null);
		SmallMapCodec codec = new SmallMapCodec();
		ExecutableCoverageMap decoded = codec.deserialize(codec.serialize(candidate));
		assertNull(decoded.completeness());
		assertEquals(CoverageMapLifecycleState.CANDIDATE, decoded.lifecycleState());
		assertTrue(ExecutableCoverageMapValidator.validate(decoded).has(ValidationCode.LIFECYCLE_NOT_PUBLISHED));
	}

	@Test void checksumChangesWithSemanticContentAndRejectsCorruption()
	{
		SmallMapCodec codec = new SmallMapCodec(); byte[] original = codec.serialize(sampleMap());
		byte[] changed = codec.serialize(map(Map.of(FOO, covered("com.foo.Different")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.FAILED)), List.of()));
		assertNotEquals(checksum(original), checksum(changed));
		String corrupt = plain(original).replace("com.foo.Service", "com.foo.ServiceX");
		CoverageMapValidationException error = assertThrows(CoverageMapValidationException.class, () -> codec.deserialize(gzip(corrupt)));
		assertEquals(ValidationCode.CHECKSUM_MISMATCH, error.getError().code()); assertEquals(ValidationCategory.CORRUPT_MAP, error.getError().category());
	}

	@Test void higherSchemaFailsBeforePartialParsing()
	{
		byte[] bytes = new SmallMapCodec().serialize(sampleMap()); String json = plain(bytes).replace("\"schemaVersion\":3", "\"schemaVersion\":4");
		CoverageMapValidationException error = assertThrows(CoverageMapValidationException.class, () -> new SmallMapCodec().deserialize(gzip(json)));
		assertEquals(ValidationCode.HIGHER_SCHEMA_VERSION, error.getError().code()); assertEquals(ValidationCategory.INCOMPATIBLE_SCHEMA, error.getError().category());
	}

	@Test void validationCategoriesSeparateSchemaStructureAndCompleteness()
	{
		ExecutableCoverageMap base = sampleMap();
		ExecutableCoverageMap oldSchema = new ExecutableCoverageMap(0, base.revision(), base.generatedAt(), base.generator(), base.tests(), base.unmapped(), base.setupScopes(), base.completeness(), base.statistics(), base.lifecycleState(), null);
		assertEquals(ValidationCategory.INCOMPATIBLE_SCHEMA, ExecutableCoverageMapValidator.validate(oldSchema).errors().get(0).category());
		ExecutableCoverageMap missingRevision = new ExecutableCoverageMap(1, null, base.generatedAt(), base.generator(), base.tests(), base.unmapped(), base.setupScopes(), base.completeness(), base.statistics(), base.lifecycleState(), null);
		assertTrue(ExecutableCoverageMapValidator.validate(missingRevision).has(ValidationCode.MISSING_REVISION));
		ExecutableCompleteness incomplete = ExecutableCompleteness.from(expectation(Set.of(FOO, BAR), Set.of(new ShardId("01"))),
				new ExecutableCollectionSummary(Set.of(FOO), List.of(new ShardId("01")), Set.of()));
		assertEquals(ValidationCategory.INCOMPLETE_MAP, ExecutableCoverageMapValidator.validate(withCompleteness(incomplete)).errors().stream().filter(e -> e.code() == ValidationCode.MISSING_TEST).findFirst().orElseThrow().category());
	}

	@Test void setupScopesSupportOneManyAndOverlap()
	{
		SetupScope one = scope("one", Set.of(new TestContainer("com.foo.FooTest")));
		SetupScope many = scope("many", Set.of(new TestContainer("com.foo.FooTest"), new TestContainer("com.foo.BarTest")));
		ExecutableCoverageMap decoded = new SmallMapCodec().deserialize(new SmallMapCodec().serialize(map(Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.SKIPPED)), List.of(one, many))));
		assertEquals(2, decoded.setupScopes().size()); assertEquals(2, decoded.setupScopes().get(0).affectedContainers().size());
		assertThrows(IllegalArgumentException.class, () -> scope("empty", Set.of()));
	}

	@Test void duplicateSetupScopeIdIsRejected()
	{
		SetupScope scope = scope("same", Set.of(new TestContainer("com.foo.FooTest")));
		ExecutableCoverageMap invalid = map(Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.FAILED)), List.of(scope, scope));
		assertTrue(ExecutableCoverageMapValidator.validate(invalid).has(ValidationCode.DUPLICATE_SETUP_SCOPE_ID));
	}

	@Test void mappedAndUnmappedOverlapIsRejectedAndAllReasonsRoundTrip()
	{
		for (UnmappedReason reason : UnmappedReason.values())
		{
			ExecutableCoverageMap decoded = new SmallMapCodec().deserialize(new SmallMapCodec().serialize(map(Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(BAR, reason)), List.of())));
			assertEquals(reason, decoded.unmapped().get(0).reason()); assertFalse(decoded.tests().containsKey(BAR));
		}
		ExecutableCoverageMap overlap = map(Map.of(FOO, covered("com.foo.Service"), BAR, covered("com.foo.Other")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.FAILED)), List.of());
		assertTrue(ExecutableCoverageMapValidator.validate(overlap).has(ValidationCode.TEST_MAPPED_AND_UNMAPPED));
	}

	@Test void completenessUsesIdentitiesNotCountsAndUnmappedCountsAsReported()
	{
		ExecutableCollectionExpectation expectation = expectation(Set.of(FOO, BAR), Set.of(new ShardId("01")));
		ExecutableCompleteness complete = ExecutableCompleteness.from(expectation, new ExecutableCollectionSummary(Set.of(FOO, BAR), List.of(new ShardId("01")), Set.of()));
		assertTrue(complete.isComplete());
		ExecutableCompleteness sameCountDifferentMembers = ExecutableCompleteness.from(expectation, new ExecutableCollectionSummary(Set.of(FOO, BAZ), List.of(new ShardId("01")), Set.of()));
		assertFalse(sameCountDifferentMembers.isComplete()); assertEquals(Set.of(BAR), sameCountDifferentMembers.missingTests()); assertEquals(Set.of(BAZ), sameCountDifferentMembers.unexpectedTests());
	}

	@Test void orchestrationCanAccountForKnownNonExecutableDeclarationsWithoutMakingThemUnmapped()
	{
		ExecutableCollectionExpectation expectation = new ExecutableCollectionExpectation(
				new ExecutableTestInventory(new CoverageMapRevision("abc123"), Set.of(FOO, BAR)),
				Set.of(new ShardId("01")), Set.of(BAR));
		ExecutableCompleteness completeness = ExecutableCompleteness.from(expectation,
				new ExecutableCollectionSummary(Set.of(FOO), List.of(new ShardId("01")), Set.of()));
		assertTrue(completeness.isComplete());
		assertEquals(Set.of(FOO, BAR), completeness.reportedTests());
		assertThrows(IllegalArgumentException.class, () -> new ExecutableCollectionExpectation(
				new ExecutableTestInventory(new CoverageMapRevision("abc123"), Set.of(FOO)), Set.of(), Set.of(BAR)));
	}

	@Test void missingDuplicateAndUnexpectedShardsAreDistinguished()
	{
		ExecutableCollectionExpectation expectation = expectation(Set.of(FOO), Set.of(new ShardId("01"), new ShardId("02")));
		ExecutableCompleteness value = ExecutableCompleteness.from(expectation, new ExecutableCollectionSummary(Set.of(FOO),
				List.of(new ShardId("01"), new ShardId("01"), new ShardId("99")), Set.of(FOO)));
		assertEquals(Set.of(new ShardId("02")), value.missingShards()); assertEquals(Set.of(new ShardId("01")), value.duplicateShards()); assertEquals(Set.of(FOO), value.duplicateTests());
		ExecutableCoverageMap invalid = withCompleteness(value);
		assertTrue(ExecutableCoverageMapValidator.validate(invalid).has(ValidationCode.UNEXPECTED_COMPLETED_SHARD));
	}

	@Test void collectorCannotHideAnExpectedShard()
	{
		ExecutableCollectionExpectation realExpectation = expectation(Set.of(FOO),
				Set.of(new ShardId("A"), new ShardId("B"), new ShardId("C")));
		ExecutableCollectionSummary internallyConsistentCollectorOutput = new ExecutableCollectionSummary(Set.of(FOO),
				List.of(new ShardId("A"), new ShardId("B")), Set.of());
		ExecutableCompleteness completeness = ExecutableCompleteness.from(realExpectation, internallyConsistentCollectorOutput);
		assertFalse(completeness.isComplete());
		assertEquals(Set.of(new ShardId("C")), completeness.missingShards());
	}

	@Test void collectionStatusesAreDistinct()
	{
		assertDoesNotThrow(() -> new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTED_EMPTY));
		assertThrows(IllegalArgumentException.class, () -> new TestCoverage(Set.of(), Set.of(), TestOutcome.PASS, CollectionStatus.COLLECTION_FAILED));
	}

	@Test void failedTestOutcomeDoesNotDiscardValidCoverageOrChangeCompleteness()
	{
		TestCoverage failedWithCoverage = new TestCoverage(Set.of("com.foo.Service"),
				Set.of(method("com.foo.Service#run()V")), TestOutcome.FAIL, CollectionStatus.COLLECTED_WITH_COVERAGE);
		TestCoverage failedWithEmptyCollection = new TestCoverage(Set.of(), Set.of(), TestOutcome.FAIL,
				CollectionStatus.COLLECTED_EMPTY);
		ExecutableCoverageMap roundTripped = new SmallMapCodec().deserialize(new SmallMapCodec().serialize(
				map(Map.of(FOO, failedWithCoverage, BAR, failedWithEmptyCollection), List.of(), List.of())));
		assertEquals(TestOutcome.FAIL, roundTripped.tests().get(FOO).outcome());
		assertEquals(CollectionStatus.COLLECTED_WITH_COVERAGE, roundTripped.tests().get(FOO).collectionStatus());
		assertEquals(CollectionStatus.COLLECTED_EMPTY, roundTripped.tests().get(BAR).collectionStatus());
		assertTrue(roundTripped.completeness().isComplete());
	}

	@Test void collectionFailureIsUnmappedAndDistinctFromTestFailure()
	{
		ExecutableCoverageMap map = map(Map.of(FOO, new TestCoverage(Set.of("com.foo.Service"), Set.of(),
				TestOutcome.FAIL, CollectionStatus.COLLECTED_WITH_COVERAGE)),
				List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.COLLECTION_FAILED)), List.of());
		assertTrue(map.tests().containsKey(FOO));
		assertFalse(map.tests().containsKey(BAR));
		assertEquals(UnmappedReason.COLLECTION_FAILED, map.unmapped().get(0).reason());
	}

	@Test void provisionalFragmentRoundTripsIncludingIncompleteAndUnmapped()
	{
		ExecutableCoverageFragment fragment = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("abc123"), new ShardId("07"), Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.COLLECTION_FAILED)), List.of(scope("scope-1", Set.of(new TestContainer("com.foo.FooTest"), new TestContainer("com.foo.BarTest")))), false);
		ExecutableCoverageFragment decoded = new ExecutableCoverageFragmentCodec().deserialize(new ExecutableCoverageFragmentCodec().serialize(fragment));
		assertFalse(decoded.collectionCompleted()); assertEquals(fragment.revision(), decoded.revision()); assertEquals(UnmappedReason.COLLECTION_FAILED, decoded.unmapped().get(0).reason()); assertEquals(2, decoded.setupScopes().get(0).affectedContainers().size());
		ExecutableCoverageFragment other = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("other"), new ShardId("08"), Map.of(), List.of(), List.of(), true);
		assertFalse(fragment.hasSameRevision(other));
	}

	@Test void fragmentValidatorRejectsMissingBindingOverlapDuplicatesAndMalformedMethods()
	{
		ExecutableCoverageFragment missing = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION, null, null, Map.of(), List.of(), List.of(), false);
		assertTrue(ExecutableCoverageMapValidator.validate(missing).has(ValidationCode.MISSING_REVISION));
		assertTrue(ExecutableCoverageMapValidator.validate(missing).has(ValidationCode.MISSING_SHARD_ID));

		ExecutableCoverageFragment overlap = new ExecutableCoverageFragment(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("r"), new ShardId("s"),
				Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(FOO, UnmappedReason.COLLECTION_FAILED),
				new ExecutableUnmappedTest(FOO, UnmappedReason.COLLECTION_FAILED)), List.of(), false);
		assertTrue(ExecutableCoverageMapValidator.validate(overlap).has(ValidationCode.TEST_MAPPED_AND_UNMAPPED));
		assertTrue(ExecutableCoverageMapValidator.validate(overlap).has(ValidationCode.DUPLICATE_TEST_IDENTITY));

		assertThrows(IllegalArgumentException.class, () -> MethodIdentity.parse("not-a-method"));
		assertThrows(CoverageMapValidationException.class, () -> new ExecutableCoverageFragmentCodec().serialize(overlap));
	}

	@Test void fragmentCodecRejectsDuplicateWireTestIdentity()
	{
		String coverage = "{\"classes\":[],\"methods\":[],\"outcome\":\"PASS\",\"collectionStatus\":\"COLLECTED_EMPTY\"}";
		String json = "{\"schemaVersion\":3,\"revision\":\"r\",\"shardId\":\"s\",\"tests\":{"
				+ "\"maven:module::com.foo.FooTest#a\":" + coverage + ",\"maven:module::com.foo.FooTest#a\":" + coverage
				+ "},\"unmapped\":[],\"setupScopes\":[],\"collection\":{\"completed\":true}}";
		IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
				() -> new ExecutableCoverageFragmentCodec().deserialize(json.getBytes(StandardCharsets.UTF_8)));
		assertEquals("Duplicate executable test identity: maven:module::com.foo.FooTest#a", failure.getCause().getMessage());
	}

	@Test void separableMethodCoverageDescriptorRoundTrips()
	{
		String hash = "sha256:" + "a".repeat(64); ExecutableCoverageMap base = sampleMap();
		ExecutableCoverageMap withReference = new ExecutableCoverageMap(base.schemaVersion(), base.revision(), base.generatedAt(), base.generator(), base.tests(), base.unmapped(), base.setupScopes(), base.completeness(), base.statistics(), base.lifecycleState(), new MethodCoverageReference("coverage-methods.json.gz", hash));
		assertEquals(hash, new SmallMapCodec().deserialize(new SmallMapCodec().serialize(withReference)).methodCoverageReference().sha256());
	}

	private static ExecutableCoverageMap sampleMap() { return map(Map.of(FOO, covered("com.foo.Service")), List.of(new ExecutableUnmappedTest(BAR, UnmappedReason.FAILED)), List.of()); }
	private static ExecutableCoverageMap map(Map<ExecutableTestIdentity, TestCoverage> tests, List<ExecutableUnmappedTest> unmapped, List<SetupScope> scopes)
	{
		Set<ExecutableTestIdentity> reported = new java.util.HashSet<>(tests.keySet()); unmapped.forEach(value -> reported.add(value.test()));
		ExecutableCompleteness completeness = ExecutableCompleteness.from(expectation(reported, Set.of(new ShardId("01"))),
				new ExecutableCollectionSummary(reported, List.of(new ShardId("01")), Set.of()));
		return new ExecutableCoverageMap(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("abc123"), Instant.parse("2026-08-30T10:00:00Z"), new GeneratorProvenance("0.2.0", "0.1.0", "0.8.15", "17"), tests, unmapped, scopes, completeness, new MapStatistics(reported.size(), tests.size(), unmapped.size(), scopes.size(), 1, 1), CoverageMapLifecycleState.PUBLISHED, null);
	}
	private static ExecutableCoverageMap withCompleteness(ExecutableCompleteness value)
	{
		return new ExecutableCoverageMap(CoverageMapContract.SCHEMA_VERSION, new CoverageMapRevision("abc123"), Instant.parse("2026-08-30T10:00:00Z"), new GeneratorProvenance("0.2.0", "0.1.0", "0.8.15", "17"), Map.of(FOO, covered("com.foo.Service")), List.of(), List.of(), value, new MapStatistics(1, 1, 0, 0, 1, 1), CoverageMapLifecycleState.PUBLISHED, null);
	}
	private static ExecutableCollectionExpectation expectation(Set<ExecutableTestIdentity> tests, Set<ShardId> shards)
	{
		return new ExecutableCollectionExpectation(new ExecutableTestInventory(new CoverageMapRevision("abc123"), tests), shards);
	}
	private static TestCoverage covered(String cls) { return new TestCoverage(Set.of(cls), Set.of(method(cls + "#run()V")), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE); }
	private static MethodIdentity method(String value) { return MethodIdentity.parse(value); }
	private static SetupScope scope(String id, Set<TestContainer> containers) { return new SetupScope(id, SetupScopeType.CONTAINER, Set.of("com.foo.Config"), containers, ExecutionTarget.parse("maven:module")); }
	private static String checksum(byte[] json) { return JsonParser.parseString(plain(json)).getAsJsonObject().get("checksum").getAsString(); }
	private static ExecutableTestIdentity executable(TestIdentity value) {
		return new ExecutableTestIdentity(ExecutionTarget.parse("maven:module"), value);
	}
	private static String plain(byte[] gzip) {
		try (var input = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gzip))) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		} catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
	}
	private static byte[] gzip(String json) {
		var bytes = new java.io.ByteArrayOutputStream();
		try (var output = new java.util.zip.GZIPOutputStream(bytes)) {
			output.write(json.getBytes(StandardCharsets.UTF_8));
		} catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
		return bytes.toByteArray();
	}
	/** Small unit fixtures use buffers; production streaming is covered by the codec suite. */
	private static final class SmallMapCodec {
		byte[] serialize(ExecutableCoverageMap map) {
			var bytes = new java.io.ByteArrayOutputStream();
			try { new ExecutableCoverageMapCodec().write(map, bytes); }
			catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
			return bytes.toByteArray();
		}
		ExecutableCoverageMap deserialize(byte[] bytes) {
			try { return new ExecutableCoverageMapCodec().readVerified(new java.io.ByteArrayInputStream(bytes)).map(); }
			catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
		}
	}

}
