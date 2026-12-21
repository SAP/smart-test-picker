// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.runtime;

import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageFragment;

import java.util.List;
import java.util.Optional;

public record FragmentProjectionResult(ExecutableCoverageFragment fragment, List<String> diagnostics,
		List<CollectorError> collectorErrors) {
	public FragmentProjectionResult {
		diagnostics = List.copyOf(diagnostics);
		collectorErrors = List.copyOf(collectorErrors);
	}

	public Optional<ExecutableCoverageFragment> successfulFragment() {
		return Optional.ofNullable(fragment);
	}

	public boolean successful() {
		return fragment != null && fragment.collectionCompleted();
	}
}
