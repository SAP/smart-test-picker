// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package a;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SkipAbortedClassTest {
    @BeforeAll static void abort() { Assumptions.assumeTrue(false, "Fixture assumption"); }
    @ParameterizedTest @ValueSource(strings = {"value"})
    void parameterized(String value) { throw new AssertionError(value); }
}
