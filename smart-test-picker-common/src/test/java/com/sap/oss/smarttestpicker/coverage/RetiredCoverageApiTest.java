// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.coverage;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RetiredCoverageApiTest {
    @org.junit.jupiter.api.Test void collectorCapabilitiesExposeOnlySupportedOutputProperties() {
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("classCoverage", "exactMethodCoverage",
                "setupScopes", "descriptorAwareMethods"), java.util.Arrays.stream(
                com.sap.oss.smarttestpicker.CollectorCapabilities.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList());
    }
    @ParameterizedTest
    @ValueSource(strings = {
            "coverage.model.CoverageMap", "coverage.model.CoverageFragment", "coverage.model.UnmappedTest",
            "coverage.model.Completeness", "coverage.model.CollectionExpectation", "coverage.model.CollectionSummary",
            "coverage.model.TestInventory", "coverage.model.PublishedTestInventory", "coverage.CoverageMapPublication",
            "coverage.serialization.CoverageMapCodec", "coverage.serialization.CoverageFragmentCodec",
            "coverage.validation.CoverageMapValidator", "selector.SchemaV2SelectionAnalyzer", "selector.SchemaV2SelectorFlow",
            "selector.SelectionContext", "selector.SelectionAnalysisResult", "selector.RevisionPreflightRequest",
            "selector.HeadTestInventoryCodec"})
    void retiredLogicalCoverageContractsAreNotLoadable(String suffix) {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.sap.oss.smarttestpicker." + suffix),
                "Only executable coverage contracts are exposed; unversioned mapper APIs are separate");
    }
}
