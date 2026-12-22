// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;

/** Build-tool method-name filters cannot distinguish declared parameter types. */
public final class MethodNameAssignment {
    private MethodNameAssignment() { }

    /**
     * Completes native Maven and Gradle selections from their effective head inventory.
     * Each signature retains its own identity and coverage; only the execution plan expands.
     * ANT has no method-name execution consumer in this library and retains exact selection.
     * External assignments must use {@link #requireCompleteOverloads} instead.
     *
     * @param selected union of selected and mandatory executable identities
     * @param effectiveHead eligible identities at head, after the target's build filters
     * @return sorted selection including every effective sibling its provider would execute
     */
    public static Set<ExecutableTestIdentity> completeSelectedGroups(Set<ExecutableTestIdentity> selected,
            Set<ExecutableTestIdentity> effectiveHead) {
        return completeGroups(selected, effectiveHead, test -> switch (test.target().buildTool()) {
            case MAVEN, GRADLE -> new OwnedMethodName(test.target(), methodName(test.test()));
            case ANT -> test;
        });
    }

    public static void requireCompleteOverloads(String target, Set<TestIdentity> assigned,
            Set<TestIdentity> effectiveSelection) {
        Set<TestIdentity> missing = completeGroups(assigned, effectiveSelection, MethodNameAssignment::methodName);
        missing.removeAll(assigned);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Partial overload assignment for " + target + "; assigned identities: "
                    + new TreeSet<>(assigned) + "; missing overloads: " + missing
                    + ". Method-name filters require all effective overloads to be assigned together.");
        }
    }

    private static <T extends Comparable<? super T>> Set<T> completeGroups(Set<T> selected, Set<T> effectiveHead,
            Function<T, ?> key) {
        Set<Object> groups = new java.util.HashSet<>();
        selected.forEach(test -> groups.add(key.apply(test)));
        Set<T> complete = new TreeSet<>(selected);
        for (T candidate : effectiveHead) if (groups.contains(key.apply(candidate))) complete.add(candidate);
        return complete;
    }

    private static MethodName methodName(TestIdentity test) {
        return new MethodName(test.className(), test.methodName());
    }

    private record MethodName(String className, String methodName) { }
    private record OwnedMethodName(ExecutionTarget target, MethodName method) { }
}
