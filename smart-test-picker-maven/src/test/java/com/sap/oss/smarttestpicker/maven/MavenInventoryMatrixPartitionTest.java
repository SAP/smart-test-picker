// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;
import static org.junit.jupiter.api.Assertions.*;

class MavenInventoryMatrixPartitionTest {
    @Test void versionPartitionsCoverEveryProviderMatrixExactlyOnce() {
        String previous = System.getProperty("stp.test.providerVersion");
        try {
            List<Supplier<Stream<Arguments>>> matrices = List.of(
                    MavenInventoryFiltersIntegrationTest::selections,
                    MavenInventoryFiltersIntegrationTest::unsupported,
                    MavenInventoryFiltersIntegrationTest::exactMappings,
                    MavenInventoryFiltersIntegrationTest::overloadedMappings);
            var expectedCounts = List.of(102, 24, 24, 6);
            for (int index = 0; index < matrices.size(); index++) {
                var matrix = matrices.get(index);
                System.clearProperty("stp.test.providerVersion");
                var all = rows(matrix);
                assertEquals(expectedCounts.get(index), all.size());
                var combined = new TreeSet<String>();
                for (String version : List.of("3.2.5", "3.5.6", "3.6.1")) {
                    System.setProperty("stp.test.providerVersion", version);
                    var partition = rows(matrix);
                    assertEquals(all.size() / 3, partition.size());
                    assertTrue(partition.stream().allMatch(row -> row.startsWith("[" + version + ",")));
                    partition.forEach(row -> assertTrue(combined.add(row), "Duplicate scenario: " + row));
                }
                assertEquals(new TreeSet<>(all), combined);
                System.setProperty("stp.test.providerVersion", "unknown");
                assertThrows(IllegalArgumentException.class, () -> rows(matrix));
            }
        } finally {
            if (previous == null) System.clearProperty("stp.test.providerVersion");
            else System.setProperty("stp.test.providerVersion", previous);
        }
    }

    private static List<String> rows(Supplier<Stream<Arguments>> matrix) {
        return matrix.get().map(row -> Arrays.toString(row.get())).toList();
    }
}
