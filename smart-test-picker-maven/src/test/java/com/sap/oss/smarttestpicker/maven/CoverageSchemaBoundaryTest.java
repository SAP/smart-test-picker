// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import org.apache.maven.plugin.Mojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class CoverageSchemaBoundaryTest {
    static Stream<org.junit.jupiter.params.provider.Arguments> invalidSchemas() {
        return Stream.of(GenerateCoverageFragmentMojo.class, GenerateReportsMojo.class,
                GenerateReactorHeadTestInventoryMojo.class, AggregateReactorCoverageFragmentMojo.class)
                .flatMap(type -> Stream.of(1, 2, 4).map(schema ->
                        org.junit.jupiter.params.provider.Arguments.of(type, schema)));
    }

    @ParameterizedTest @MethodSource("invalidSchemas")
    void unsupportedSchemaIsRejectedBeforeSkippingOrReadingInputs(Class<? extends Mojo> type, int schema) throws Exception {
        Mojo mojo = type.getConstructor().newInstance();
        set(mojo, "schemaVersion", schema);
        if (mojo instanceof GenerateCoverageFragmentMojo) {
            set(mojo, "revision", "revision");
            set(mojo, "shardId", "shard");
        }
        if (mojo instanceof GenerateCoverageFragmentMojo || mojo instanceof GenerateReportsMojo)
            set(mojo, "coverageCollector", "ASM");
        var failure = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(failure.getMessage().contains("Unsupported") && failure.getMessage().contains("schema"), failure.getMessage());
        assertTrue(failure.getMessage().contains(Integer.toString(schema)), failure.getMessage());
    }

    private static void set(Object value, String name, Object fieldValue) throws Exception {
        var field = value.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(value, fieldValue);
    }
}
