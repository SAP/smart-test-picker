// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.util.Set;

import com.sap.oss.smarttestpicker.coverage.model.ExecutableCoverageMap;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;

/** Revision-bound native schema-v3 input; target ownership is never projected away. */
public record ExecutableSelectionContext(ExecutableCoverageMap map, String headRevision,
        Set<ExecutableTestIdentity> headTests, Set<String> changedClasses,
        Set<String> changedPaths, Set<String> changedTestContainers)
{
    public ExecutableSelectionContext {
        headTests = Set.copyOf(headTests);
        changedClasses = Set.copyOf(changedClasses);
        changedPaths = Set.copyOf(changedPaths);
        changedTestContainers = Set.copyOf(changedTestContainers);
    }
}
