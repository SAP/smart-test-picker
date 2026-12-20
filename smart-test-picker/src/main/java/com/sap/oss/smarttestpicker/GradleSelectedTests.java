// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.io.File;
import java.io.Serializable;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import com.google.gson.Gson;
import com.sap.oss.smarttestpicker.coverage.model.BuildTool;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.selector.MethodNameAssignment;
import com.sap.oss.smarttestpicker.selector.SelectionOutput;
import com.sap.oss.smarttestpicker.selector.WorkspaceRevisionVerifier;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.tasks.testing.Test;

/** Routes a common-core decision to real Test tasks without expanding logical names. */
final class GradleSelectedTests {
    private GradleSelectedTests() {}

    static boolean requested(Project root, String name) {
        return root.getGradle().getStartParameter().getTaskNames().stream()
                .anyMatch(value -> value.equals(name) || value.equals(":" + name));
    }

    static void useRootCoordinator(Project root) {
        // An unqualified task name also selects namesakes in child projects. Only the root
        // owns the executable decision; child legacy coordinators must not execute it again.
        for (Project child : root.getSubprojects()) {
            if (!child.getPlugins().hasPlugin("com.sap.oss.smart-test-picker")) continue;
            child.getTasks().matching(task -> Set.of("selectTests", "smartTest").contains(task.getName()))
                    .configureEach(task -> {
                        task.setEnabled(false);
                        task.setDependsOn(List.of());
                    });
        }
    }

    static void configure(Project root, List<Test> targets, Map<String, GradleTestSelection> selections, String head) {
        if (requested(root, "selectTests")) throw new GradleException("Run selectTests and smartTest in separate invocations");
        File selectedFile = root.getLayout().getBuildDirectory().file("selected-tests.json").get().getAsFile();
        File reportFile = root.getLayout().getBuildDirectory().file("explicit-pr-selection-result.json").get().getAsFile();
        SelectionOutput output;
        try {
            var report = com.google.gson.JsonParser.parseString(Files.readString(reportFile.toPath())).getAsJsonObject();
            if (!"SELECTION_RESULT".equals(report.get("status").getAsString()))
                throw new IllegalArgumentException("Explicit selection is not executable: " + report.get("status"));
            if (!head.equals(report.get("headRevision").getAsString()))
                throw new IllegalArgumentException("Selection revision differs from the requested head");
            output = new Gson().fromJson(Files.readString(selectedFile.toPath()), SelectionOutput.class);
            if (output.getSelectedExecutableTests() == null)
                throw new IllegalArgumentException("Schema-v3 smartTest requires executable selected identities");
            var reported = report.getAsJsonObject("selectionOutput");
            if (!new Gson().toJsonTree(output).equals(reported))
                throw new IllegalArgumentException("Selected tests differ from the explicit selection result");
        } catch (Exception failure) {
            throw new GradleException("Cannot execute schema-v3 selection; run selectTests first: " + failure.getMessage(), failure);
        }
        Map<String, Set<TestIdentity>> chosen = new TreeMap<>();
        for (String value : output.getSelectedExecutableTests()) {
            var identity = ExecutableTestIdentity.parse(value);
            if (identity.target().buildTool() != BuildTool.GRADLE || !selections.containsKey(identity.target().targetId()))
                throw new GradleException("Unknown selected Gradle target: " + identity.target());
            chosen.computeIfAbsent(identity.target().targetId(), ignored -> new TreeSet<>()).add(identity.test());
        }
        boolean full = "FULL_SUITE".equals(output.getStatus());
        if (!Set.of("FULL_SUITE", "SELECTED", "NONE").contains(output.getStatus()))
            throw new GradleException("Unsafe selection status: " + output.getStatus());
        var validation = root.getTasks().register("validateGradleSelectedTests", task -> {
            task.setDescription("Validates selected executable identities against the original Test selections");
            task.doLast(new Validate(root.getProjectDir(), head, selections, chosen));
        });
        for (Test target : targets) validation.configure(task -> task.dependsOn(target.getTestClassesDirs()));
        root.getTasks().named("smartTest", Test.class, coordinator -> {
            coordinator.setEnabled(false);
            coordinator.dependsOn(validation);
            for (Test target : targets) {
                var tests = chosen.getOrDefault(target.getPath(), Set.of());
                if (!full && tests.isEmpty()) {
                    // A selected task may depend on another Test task; that dependency must not widen selection.
                    target.onlyIf(task -> false);
                    continue;
                }
                if (!full) GradleExecutableAssignmentRouter.configureFilter(target, tests);
                target.dependsOn(validation);
                coordinator.dependsOn(target);
            }
        });
    }

    private record Validate(File workspace, String head, Map<String, GradleTestSelection> selections,
                            Map<String, Set<TestIdentity>> chosen) implements Action<Task>, Serializable {
        @Override public void execute(Task ignored) {
            WorkspaceRevisionVerifier.requireHead(workspace, head);
            for (var entry : chosen.entrySet()) {
                var effective = selections.get(entry.getKey()).discover();
                var outside = new TreeSet<>(entry.getValue()); outside.removeAll(effective);
                if (!outside.isEmpty()) throw new GradleException("Selected tests outside effective selection for "
                        + entry.getKey() + ": " + outside);
                MethodNameAssignment.requireCompleteOverloads(entry.getKey(), entry.getValue(), effective);
            }
        }
    }
}
