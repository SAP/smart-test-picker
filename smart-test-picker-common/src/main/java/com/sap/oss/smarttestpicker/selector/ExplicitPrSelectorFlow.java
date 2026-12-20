// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.io.File;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.List;

import com.google.gson.stream.JsonReader;
import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.CoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.Completeness;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.MapStatistics;
import com.sap.oss.smarttestpicker.coverage.model.MethodIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestCoverage;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.UnmappedTest;
import com.sap.oss.smarttestpicker.coverage.serialization.CoverageMapCodec;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;

/** Build-tool-neutral selection for frozen PR commits, preserving schema-v3 execution ownership. */
public final class ExplicitPrSelectorFlow
{
	/** Load the inventory matching the map schema; never downgrade executable selection. */
	public ExplicitPrSelectionResult selectFiles(File map, File inventory, File projectDir,
			String integration, String base, String head, int maxDistance, List<String> triggers)
	{
		try {
			if (map == null || !map.isFile()) return error("Coverage map not found");
			if (schemaVersion(map.toPath()) == CoverageMapContract.SCHEMA_V3)
				return selectExecutable(map, projectDir, new ExecutableHeadTestInventoryCodec().read(inventory),
						integration, base, head, maxDistance, triggers);
			return select(map, projectDir, new HeadTestInventoryCodec().read(inventory),
					integration, base, head, maxDistance, triggers);
		} catch (Exception failure) { return error("Explicit PR selection failed: " + safeMessage(failure)); }
	}

	/** Native v3 entry point. The executable inventory is authoritative, never reconstructed. */
	public ExplicitPrSelectionResult selectExecutable(File mapFile, File projectDir,
			ExecutableHeadTestInventory inventory, String integration, String base, String head,
			int maxDistance, List<String> triggers)
	{
		try {
			if (mapFile == null || !mapFile.isFile()) return error("Coverage map not found");
			if (inventory == null) return error("Authoritative PR-head test inventory unavailable");
			ExecutableCoverageMap map = new ExecutableCoverageMapCodec().read(mapFile.toPath());
			RevisionPreflightResult preflight = new RevisionPreflight().evaluateExecutable(projectDir, map,
					integration, base, head, maxDistance);
			if (preflight.status() == RevisionPreflightStatus.BASE_OUT_OF_DATE)
				return ExplicitPrSelectionResult.failure(ExplicitPrSelectionStatus.BASE_OUT_OF_DATE, preflight.reason());
			if (preflight.status() == RevisionPreflightStatus.ERROR) return error(preflight.reason());
			String invalid = inventoryMismatch(projectDir, inventory.revision(), head);
			if (invalid != null) return error(invalid);
			var fallbackContext = new ExecutableSelectionContext(map, new GitRevisionAccess(projectDir).resolveCommit(head),
					inventory.runnableTests(), Set.of(), Set.of(), Set.of());
			if (preflight.status() == RevisionPreflightStatus.FULL_SUITE)
				return ExplicitPrSelectionResult.executableSelection(SchemaTestSelector.executableFullSuite(preflight.reason()), fallbackContext);
			var source = new SchemaV2SelectionAnalyzer().explicitChanges(projectDir,
					preflight.effectiveInterval().orElseThrow(), triggers);
			if (source.unsafeReason() != null)
				return ExplicitPrSelectionResult.executableSelection(SchemaTestSelector.executableFullSuite(source.unsafeReason()), fallbackContext);
			var context = new ExecutableSelectionContext(map, new GitRevisionAccess(projectDir).resolveCommit(head),
					inventory.runnableTests(), source.changedClasses(), source.changedPaths(), source.changedTestContainers());
			return ExplicitPrSelectionResult.executableSelection(new SchemaTestSelector().selectExecutable(context), context);
		} catch (Exception failure) {
			return error("Explicit PR selection failed: " + safeMessage(failure));
		}
	}

	public ExplicitPrSelectionResult select(File mapFile, File projectDir, HeadTestInventory prHeadInventory,
			String integrationRevision, String prBaseRevision, String prHeadRevision, int maxCommitDistance,
			List<String> fullSuiteTriggers)
	{
		try
		{
			if (mapFile == null || !mapFile.isFile()) return error("Coverage map not found");
			if (prHeadInventory == null) return error("Authoritative PR-head test inventory unavailable");
			if (schemaVersion(mapFile.toPath()) == CoverageMapContract.SCHEMA_V3)
				return error("Schema-v3 selection requires an executable head inventory and selectExecutable");
			CoverageMap map = selectionMap(mapFile.toPath());
			RevisionPreflightResult preflight = new RevisionPreflight().evaluate(projectDir,
					new RevisionPreflightRequest(map, integrationRevision, prBaseRevision, prHeadRevision,
							maxCommitDistance));
			if (preflight.status() == RevisionPreflightStatus.BASE_OUT_OF_DATE)
				return ExplicitPrSelectionResult.failure(ExplicitPrSelectionStatus.BASE_OUT_OF_DATE,
						preflight.reason());
			if (preflight.status() == RevisionPreflightStatus.ERROR) return error(preflight.reason());
			String invalid = inventoryMismatch(projectDir, prHeadInventory.revision(), prHeadRevision);
			if (invalid != null) return error(invalid);
			SchemaTestSelector selector = new SchemaTestSelector();
			if (preflight.status() == RevisionPreflightStatus.FULL_SUITE)
				return ExplicitPrSelectionResult.selection(
						selector.select(SelectionAnalysisResult.runAll(preflight.reason())), null);

			SelectionRevisionInterval interval = preflight.effectiveInterval().orElseThrow();
			SelectionAnalysisResult analysis = new SchemaV2SelectionAnalyzer().analyzeExplicit(map, projectDir,
					prHeadInventory, interval, fullSuiteTriggers == null ? List.of() : fullSuiteTriggers);
			return ExplicitPrSelectionResult.selection(selector.select(analysis), analysis.context().orElse(null));
		}
		catch (Exception e)
		{
			return error("Explicit PR selection failed: " + safeMessage(e));
		}
	}

	/**
	 * Compatibility loader for publication validation and logical diagnostics, not v3 selection.
	 * Native v3 decisions use selectExecutable and never pass through this projection.
	 */
	public static CoverageMap selectionMap(Path path) throws IOException
	{
		if (schemaVersion(path) != CoverageMapContract.SCHEMA_V3)
			return new CoverageMapCodec().deserialize(Files.readAllBytes(path));
		ExecutableCoverageMap source = new ExecutableCoverageMapCodec().read(path);
		Map<TestIdentity, TestCoverage> tests = new TreeMap<>();
		source.tests().forEach((identity, coverage) -> tests.merge(identity.test(), coverage,
				ExplicitPrSelectorFlow::mergeCoverage));
		Map<TestIdentity, UnmappedTest> unmapped = new TreeMap<>();
		source.unmapped().forEach(value -> unmapped.putIfAbsent(value.test().test(),
				new UnmappedTest(value.test().test(), value.reason())));
		unmapped.keySet().forEach(tests::remove);
		Set<TestIdentity> expected = logical(source.completeness().expectedTests());
		Set<TestIdentity> reported = logical(source.completeness().reportedTests());
		Completeness completeness = new Completeness(expected, reported,
				source.completeness().expectedShards(), source.completeness().completedShards(),
				logical(source.completeness().missingTests()), logical(source.completeness().unexpectedTests()),
				source.completeness().missingShards(), source.completeness().duplicateShards(),
				logical(source.completeness().duplicateTests()));
		long classEdges = tests.values().stream().mapToLong(value -> value.coveredClasses().size()).sum();
		long methodEdges = tests.values().stream().mapToLong(value -> value.coveredMethods().size()).sum();
		List<com.sap.oss.smarttestpicker.coverage.model.SetupScope> scopes = source.setupScopes().stream()
				.map(scope -> new com.sap.oss.smarttestpicker.coverage.model.SetupScope(
						scope.owner() + "::" + scope.id(), scope.type(), scope.coveredClasses(),
						scope.affectedContainers(), scope.owner())).toList();
		return new CoverageMap(CoverageMapContract.SCHEMA_VERSION, source.revision(), source.generatedAt(),
				source.generator(), tests, new ArrayList<>(unmapped.values()), scopes, completeness,
				new MapStatistics(expected.size(), tests.size(), unmapped.size(), source.setupScopes().size(),
						classEdges, methodEdges), source.lifecycleState(), source.methodCoverageReference());
	}

	/** Inspect only the schema field, supporting legacy JSON and gzip executable maps. */
	public static int schemaVersion(Path path) throws IOException
	{
		try (BufferedInputStream file = new BufferedInputStream(Files.newInputStream(path)))
		{
			file.mark(2);
			boolean gzip = file.read() == 0x1f && file.read() == 0x8b;
			file.reset();
			try (InputStream input = gzip ? new GZIPInputStream(file) : file;
				 JsonReader reader = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8)))
			{
				reader.beginObject();
				while (reader.hasNext())
				{
					if (reader.nextName().equals("schemaVersion")) { return reader.nextInt(); }
					reader.skipValue();
				}
				throw new IOException("Coverage map has no schemaVersion");
			}
		}
	}

	private static Set<TestIdentity> logical(Set<com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity> values)
	{
		TreeSet<TestIdentity> result = new TreeSet<>();
		values.forEach(value -> result.add(value.test()));
		return result;
	}

	private static TestCoverage mergeCoverage(TestCoverage left, TestCoverage right)
	{
		TreeSet<String> classes = new TreeSet<>(left.coveredClasses()); classes.addAll(right.coveredClasses());
		TreeSet<MethodIdentity> methods = new TreeSet<>(left.coveredMethods()); methods.addAll(right.coveredMethods());
		CollectionStatus status = classes.isEmpty() ? CollectionStatus.COLLECTED_EMPTY
				: CollectionStatus.COLLECTED_WITH_COVERAGE;
		return new TestCoverage(classes, methods, left.outcome(), status);
	}

	private static ExplicitPrSelectionResult error(String reason)
	{
		return ExplicitPrSelectionResult.failure(ExplicitPrSelectionStatus.ERROR, reason);
	}
	private static String inventoryMismatch(File projectDir, String inventoryRevision, String head)
	{
		String prefix = "HEAD_INVENTORY_REVISION_MISMATCH: ";
		if (inventoryRevision == null || inventoryRevision.isBlank()) return prefix + "inventory revision is missing";
		GitRevisionAccess git = new GitRevisionAccess(projectDir);
		String resolved;
		try { resolved = git.resolveCommit(inventoryRevision); }
		catch (RuntimeException failure) { return prefix + "inventory revision cannot be resolved"; }
		if (!resolved.equalsIgnoreCase(inventoryRevision)) return prefix + "inventory revision must be a full frozen commit ID";
		if (!resolved.equalsIgnoreCase(git.resolveCommit(head))) return prefix + "inventory revision does not equal prHeadRevision";
		return null;
	}
	private static String safeMessage(Exception e)
	{
		return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
	}
}
