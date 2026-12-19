// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GradleInventoryMatrixPartitionTest {
    @Test void versionPartitionsCoverTheOriginalMatrixExactlyOnce() {
        String previous = System.getProperty("stp.test.gradleVersion");
        try {
            System.clearProperty("stp.test.gradleVersion");
            var all = rows();
            assertEquals(64, all.size());
            var combined = new TreeSet<String>();
            for (String version : List.of("8.14", "9.5.1", "9.7.1", "9.9.1")) {
                System.setProperty("stp.test.gradleVersion", version);
                var partition = rows();
                assertEquals(16, partition.size());
                assertTrue(partition.stream().allMatch(row -> row.startsWith("[" + version + ",")));
                partition.forEach(row -> assertTrue(combined.add(row), "Duplicate scenario: " + row));
            }
            assertEquals(new TreeSet<>(all), combined);
            System.setProperty("stp.test.gradleVersion", "unknown");
            assertThrows(IllegalArgumentException.class, GradleInventoryMatrixPartitionTest::rows);
        } finally {
            if (previous == null) System.clearProperty("stp.test.gradleVersion");
            else System.setProperty("stp.test.gradleVersion", previous);
        }
    }

    private static List<String> rows() {
        return GradleInventoryFiltersFunctionalTest.selections().map(row -> Arrays.toString(row.get())).toList();
    }
}
