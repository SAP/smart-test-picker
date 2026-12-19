// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package a;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Disabled
class SkipDisabledShapesTest {
    @RepeatedTest(2) void repeated() { throw new AssertionError("Disabled repetition"); }
    @TestFactory java.util.stream.Stream<DynamicTest> factory() {
        throw new AssertionError("Disabled factory");
    }
}
