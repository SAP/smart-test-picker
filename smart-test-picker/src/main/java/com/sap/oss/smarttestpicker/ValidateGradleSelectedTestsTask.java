// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.selector.MethodNameAssignment;
import com.sap.oss.smarttestpicker.selector.WorkspaceRevisionVerifier;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Validates the frozen executable decision against the current workspace and original Test filters. */
@DisableCachingByDefault(because = "Validation must check the current Git HEAD before test execution")
public abstract class ValidateGradleSelectedTestsTask extends DefaultTask {
    private final List<GradleTestSelection> selections = new ArrayList<>();

    /** Git workspace whose HEAD must match the selected revision. */
    @Internal public abstract DirectoryProperty getWorkspace();

    /** Revision for which the executable decision was produced. */
    @Input public abstract Property<String> getHeadRevision();

    /** Complete executable identities selected by the common selector. */
    @Input public abstract ListProperty<String> getSelectedIdentities();

    /** Original effective Test selections, captured before assignment filters are installed. */
    @Nested public List<GradleTestSelection> getSelections() { return selections; }

    /** Checks target membership and overload completeness without accessing project or task objects. */
    @TaskAction public void validateSelection() {
        WorkspaceRevisionVerifier.requireHead(getWorkspace().get().getAsFile(), getHeadRevision().get());
        Map<String, Set<TestIdentity>> chosen = new TreeMap<>();
        for (String value : getSelectedIdentities().get()) {
            var identity = ExecutableTestIdentity.parse(value);
            chosen.computeIfAbsent(identity.target().targetId(), ignored -> new TreeSet<>()).add(identity.test());
        }
        for (var entry : chosen.entrySet()) {
            var selection = selections.stream().filter(value -> value.getTaskPath().get().equals(entry.getKey()))
                    .findFirst().orElseThrow(() -> new GradleException("Unknown selected Gradle target: " + entry.getKey()));
            var effective = selection.discover();
            var outside = new TreeSet<>(entry.getValue());
            outside.removeAll(effective);
            if (!outside.isEmpty()) throw new GradleException("Selected tests outside effective selection for "
                    + entry.getKey() + ": " + outside);
            MethodNameAssignment.requireCompleteOverloads(entry.getKey(), entry.getValue(), effective);
        }
    }
}
