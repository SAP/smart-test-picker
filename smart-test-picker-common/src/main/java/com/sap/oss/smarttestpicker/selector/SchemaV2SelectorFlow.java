// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.io.File;
import java.io.IOException;
import java.util.List;

/** Single adapter-facing schema-v2 selector flow. */
public final class SchemaV2SelectorFlow
{
	public SelectionOutput select(File mapFile, File inventoryFile, File projectDir,
			int maxCommitDistance, List<String> fullSuiteTriggers)
	{
		boolean executable = false;
		try {
			executable = mapFile != null && mapFile.isFile() && ExplicitPrSelectorFlow.schemaVersion(mapFile.toPath()) == 3;
		} catch (IOException | RuntimeException ignored) {
			// The legacy analyzer retains its existing fail-open policy for unreadable inputs.
		}
		if (executable)
			throw new IllegalArgumentException("Schema-v3 selection requires executable inventory and frozen PR revisions; use ExplicitPrSelectorFlow");
		HeadTestInventory inventory;
		try
		{
			inventory = new HeadTestInventoryCodec().read(inventoryFile);
		}
		catch (IOException | RuntimeException e)
		{
			return new SelectionOutput("FULL_SUITE", e.getMessage(), List.of(), java.util.Map.of());
		}
		SelectionAnalysisResult analysis = new SchemaV2SelectionAnalyzer().analyze(mapFile, projectDir,
				inventory, maxCommitDistance, fullSuiteTriggers == null ? List.of() : fullSuiteTriggers);
		return new SchemaTestSelector().select(analysis);
	}
}
