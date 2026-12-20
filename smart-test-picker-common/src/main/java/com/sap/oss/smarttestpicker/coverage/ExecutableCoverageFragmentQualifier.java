// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.coverage;


import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageFragment;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;

/** Exact-target ownership validation for executable collection results. */
public final class ExecutableCoverageFragmentQualifier {
	public void requireTarget(ExecutableCoverageFragment fragment, ExecutionTarget expected) {
		if (fragment == null || expected == null) throw new IllegalArgumentException("Fragment and execution target are required");
		fragment.tests().keySet().forEach(identity -> require(identity, expected));
		fragment.unmapped().forEach(value -> require(value.test(), expected));
		fragment.setupScopes().forEach(scope -> {
			if (!expected.equals(scope.owner())) throw new IllegalArgumentException("Setup scope target mismatch: configured "
					+ expected + " but scope " + scope.id() + " belongs to " + scope.owner());
		});
	}

	private static void require(ExecutableTestIdentity identity, ExecutionTarget expected) {
		if (!expected.equals(identity.target()))
			throw new IllegalArgumentException("Execution target mismatch: configured " + expected
					+ " but identity belongs to " + identity.target());
	}
}
