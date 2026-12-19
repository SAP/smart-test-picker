// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package a;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SkipAfterAllTest {
    @AfterAll static void abort() { Assumptions.assumeTrue(false, "After all tests ran"); }
    @Test void ordinary() { Assertions.assertEquals(1, new AValue().value()); }
    @ParameterizedTest @ValueSource(strings = {"value"})
    void parameterized(String value) {
        Assertions.assertEquals("value", value);
        Assertions.assertEquals(1, new AValue().value());
    }
}
