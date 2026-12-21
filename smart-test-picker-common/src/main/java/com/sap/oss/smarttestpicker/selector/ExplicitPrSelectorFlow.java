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
import java.util.Set;
import java.util.List;

import com.google.gson.stream.JsonReader;
import com.sap.oss.smarttestpicker.coverage.CoverageMapContract;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;

/** Build-tool-neutral selection for frozen PR commits, preserving schema-v3 execution ownership. */
public final class ExplicitPrSelectorFlow
{
	/** Load a published executable map and its head-bound executable inventory. */
	public ExplicitPrSelectionResult selectFiles(File map, File inventory, File projectDir,
			String integration, String base, String head, int maxDistance, List<String> triggers)
	{
		try {
			if (map == null || !map.isFile()) return error("Coverage map not found");
			int schema = schemaVersion(map.toPath());
			if (schema != CoverageMapContract.SCHEMA_VERSION) return error("Unsupported coverage schema: " + schema + "; only 3 is supported");
			return selectExecutable(map, projectDir, new ExecutableHeadTestInventoryCodec().read(inventory),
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
			var source = new FrozenRevisionChanges().explicitChanges(projectDir,
					preflight.effectiveInterval().orElseThrow(), triggers, inventory.runnableTests());
			var context = new ExecutableSelectionContext(map, new GitRevisionAccess(projectDir).resolveCommit(head),
					inventory.runnableTests(), source.changedClasses(), source.changedPaths(), source.changedTestContainers());
			if (source.unsafeReason() != null)
				return ExplicitPrSelectionResult.executableSelection(SchemaTestSelector.executableFullSuite(source.unsafeReason()), context);
			return ExplicitPrSelectionResult.executableSelection(new SchemaTestSelector().selectExecutable(context), context);
		} catch (Exception failure) {
			return error("Explicit PR selection failed: " + safeMessage(failure));
		}
	}

	/** Inspect schema metadata before loading the native map. */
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
