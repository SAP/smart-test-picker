// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoverageCollectorBackendTest {
	@Test
	void backendsRetainTheirCollectorTypes() {
		// Capabilities are checked against collected output in GradleCollectorBackendFunctionalTest.
		assertEquals(CoverageCollectorType.ASM, new AsmCoverageCollectorBackend(null).type());
		assertEquals(CoverageCollectorType.JACOCO, new JacocoCoverageCollectorBackend(null).type());
	}

}
