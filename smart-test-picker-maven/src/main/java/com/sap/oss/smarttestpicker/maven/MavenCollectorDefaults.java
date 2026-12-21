// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import com.sap.oss.smarttestpicker.StpCollectorSelection;

/** Collector selection for executable Maven mapping; ASM is the default. */
final class MavenCollectorDefaults {
    private MavenCollectorDefaults() { }

    static StpCollectorSelection resolve(String configured) {
        if (configured == null || configured.isBlank()) {
            return StpCollectorSelection.ASM;
        }
        return StpCollectorSelection.parse(configured);
    }
}
