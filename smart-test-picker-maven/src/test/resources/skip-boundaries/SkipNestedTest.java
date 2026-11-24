// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package a;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SkipNestedTest {
    @Nested @Disabled
    class DisabledGroup {
        @Test void ordinary() { throw new AssertionError("Disabled body"); }
        @ParameterizedTest @ValueSource(strings = {"value"})
        void parameterized(String value) { throw new AssertionError(value); }
    }
}
