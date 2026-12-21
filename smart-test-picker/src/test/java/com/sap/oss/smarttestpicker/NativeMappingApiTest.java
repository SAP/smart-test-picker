// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NativeMappingApiTest {
    @ParameterizedTest
    @ValueSource(strings = {"getExecutionTarget", "getExecutableInventoryDiscovery"})
    void obsoleteSyntheticTargetAndDiscoverySwitchAreNotPublicOptions(String method) {
        assertThrows(NoSuchMethodException.class, () -> SmartTestPickerExtension.class.getMethod(method));
    }
}
