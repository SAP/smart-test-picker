// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.util.Objects;
import java.util.Optional;

/** Keeps integration eligibility separate from the existing selector-output contract. */
public record ExplicitPrSelectionResult(ExplicitPrSelectionStatus status, SelectionOutput selectionOutput,
		String reason, ExecutableSelectionContext executableSelectionContext)
{
	public ExplicitPrSelectionResult
	{
		Objects.requireNonNull(status, "status");
		if ((status == ExplicitPrSelectionStatus.SELECTION_RESULT) != (selectionOutput != null))
			throw new IllegalArgumentException("Only SELECTION_RESULT may contain selector output");
		if (status != ExplicitPrSelectionStatus.SELECTION_RESULT) Objects.requireNonNull(reason, "reason");
	}

	public static ExplicitPrSelectionResult failure(ExplicitPrSelectionStatus status, String reason)
	{
		return new ExplicitPrSelectionResult(status, null, reason, null);
	}

	public Optional<SelectionOutput> output() { return Optional.ofNullable(selectionOutput); }
	public Optional<ExecutableSelectionContext> executableContext() { return Optional.ofNullable(executableSelectionContext); }

	public static ExplicitPrSelectionResult executableSelection(SelectionOutput output, ExecutableSelectionContext context) {
		return new ExplicitPrSelectionResult(ExplicitPrSelectionStatus.SELECTION_RESULT, output, null, context);
	}
}
