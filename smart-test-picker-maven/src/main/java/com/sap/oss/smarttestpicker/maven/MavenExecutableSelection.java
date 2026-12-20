// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Plugin;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity;
import com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget;
import com.sap.oss.smarttestpicker.coverage.model.TestIdentity;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventory;
import com.sap.oss.smarttestpicker.selector.MethodNameAssignment;
import com.sap.oss.smarttestpicker.selector.SelectionOutput;
import com.sap.oss.smarttestpicker.selector.WorkspaceRevisionVerifier;

/** Native executable inventory and provider routing; selection policy lives exclusively in common. */
final class MavenExecutableSelection {
    private record ProviderTarget(MavenProject project, String provider, String execution, ExecutionTarget target) {}
    private final File root;
    private final List<MavenProject> projects;
    private final MavenProviderSelection discovery;
    private final MavenSession session;
    private final List<ProviderTarget> targets = new ArrayList<>();
    private final Map<ExecutionTarget, Set<TestIdentity>> effective = new TreeMap<>();

    MavenExecutableSelection(File root, List<MavenProject> projects, MavenProviderSelection discovery, MavenSession session) {
        this.root = root;
        this.projects = List.copyOf(projects);
        this.discovery = discovery;
        this.session = session;
    }

    ExecutableHeadTestInventory inventory(String revision) throws Exception {
        revision = WorkspaceRevisionVerifier.requireHead(root, revision);
        targets.clear();
        effective.clear();
        Set<ExecutableTestIdentity> tests = new TreeSet<>();
        var resolver = new MavenExecutionTargetResolver();
        for (MavenProject project : projects) {
            if ("pom".equals(project.getPackaging())) continue;
            if (!Files.isDirectory(java.nio.file.Path.of(project.getBuild().getTestOutputDirectory()))) {
                if (project.getTestCompileSourceRoots().stream().map(java.nio.file.Path::of).noneMatch(Files::isDirectory)) continue;
                throw new IllegalArgumentException("Compiled test output is unavailable for " + project.getId() + "; run test-compile before selection");
            }
            String selectedProvider = property(project, "executionType");
            String selectedExecution = property(project, "executionId");
            String profile = property(project, "executionProfile");
            if (selectedProvider != null && !Set.of("surefire", "failsafe").contains(selectedProvider))
                throw new IllegalArgumentException("Unsupported Maven selection provider: " + selectedProvider);
            if (selectedProvider != null && selectedExecution == null)
                selectedExecution = selectedProvider.equals("surefire") ? "default-test" : "default-integration-test";
            boolean matchedScope = selectedProvider == null;
            for (String provider : List.of("surefire", "failsafe")) {
                Plugin plugin = project.getPlugin("org.apache.maven.plugins:maven-" + provider + "-plugin");
                if (plugin == null) continue;
                Set<String> executions = new TreeSet<>();
                if (provider.equals("surefire")) executions.add("default-test");
                plugin.getExecutions().stream().filter(execution -> !"none".equals(execution.getPhase())
                        && execution.getGoals().contains(provider.equals("surefire") ? "test" : "integration-test"))
                        .forEach(execution -> executions.add(execution.getId()));
                plugin.getExecutions().stream().filter(execution -> "none".equals(execution.getPhase()))
                        .forEach(execution -> executions.remove(execution.getId()));
                for (String id : executions) {
                    boolean inScope = selectedProvider == null || provider.equals(selectedProvider) && id.equals(selectedExecution);
                    matchedScope |= inScope;
                    ExecutionTarget target = selectedProvider == null && provider.equals("surefire") && id.equals("default-test")
                            ? resolver.resolve(root, project) : resolver.resolve(root, project, provider, id, inScope ? profile : null);
                    Set<TestIdentity> selected = inScope ? MavenHeadTestInventory.discoverExecutableTests(project,
                            provider, id, target.toString(), property(project, "testFilter"), discovery) : Set.of();
                    effective.put(target, selected);
                    targets.add(new ProviderTarget(project, provider, id, target));
                    selected.forEach(test -> tests.add(new ExecutableTestIdentity(target, test)));
                }
            }
            if (!matchedScope) throw new IllegalArgumentException("Unknown Maven selection execution in " + project.getId()
                    + ": " + selectedProvider + "/" + selectedExecution);
        }
        return ExecutableHeadTestInventory.atRevision(revision, tests);
    }

    private String property(MavenProject project, String name) {
        String key = "smartTestPicker." + name;
        String value = session.getUserProperties().getProperty(key, project.getProperties().getProperty(key));
        return value == null || value.isBlank() ? null : value.trim();
    }

    void route(SelectionOutput output) throws Exception {
        if ("FULL_SUITE".equals(output.getStatus())) return;
        if (output.getSelectedExecutableTests() == null) throw new IllegalArgumentException("Executable selection is required");
        Map<ExecutionTarget, Set<TestIdentity>> selected = new TreeMap<>();
        for (String value : output.getSelectedExecutableTests()) {
            var identity = ExecutableTestIdentity.parse(value);
            if (!effective.getOrDefault(identity.target(), Set.of()).contains(identity.test()))
                throw new IllegalArgumentException("Selected identity is outside Maven effective selection: " + identity);
            selected.computeIfAbsent(identity.target(), ignored -> new TreeSet<>()).add(identity.test());
        }
        for (var entry : selected.entrySet()) MethodNameAssignment.requireCompleteOverloads(entry.getKey().toString(),
                entry.getValue(), effective.get(entry.getKey()));
        // Pin both provider and execution configuration; a POM includesFile or includes list cannot widen it.
        for (var target : targets) {
            var tests = selected.getOrDefault(target.target(), Set.of());
            String pattern = tests.isEmpty() ? "__stp_no_selected_tests__" : tests.stream()
                    .map(test -> MavenMethodIncludes.include(test.className(), test.methodName(), false))
                    .sorted().collect(java.util.stream.Collectors.joining(","));
            Plugin plugin = target.project().getPlugin("org.apache.maven.plugins:maven-" + target.provider() + "-plugin");
            if (target.execution().equals("default-test") || target.execution().equals("default-integration-test")) {
                Xpp3Dom config = copy(plugin.getConfiguration()); pin(config, pattern); plugin.setConfiguration(config);
            }
            var execution = plugin.getExecutions().stream().filter(value -> value.getId().equals(target.execution())).findFirst().orElse(null);
            if (execution == null) {
                execution = new org.apache.maven.model.PluginExecution(); execution.setId(target.execution());
                plugin.addExecution(execution);
            }
            Xpp3Dom config = copy(execution.getConfiguration()); pin(config, pattern); execution.setConfiguration(config);
            java.nio.file.Path file = java.nio.file.Path.of(target.project().getBuild().getDirectory(), "stp",
                    "selected-" + target.provider() + "-" + target.execution() + ".includes");
            Files.createDirectories(file.getParent()); Files.writeString(file, pattern + "\n");
        }
    }

    void verify(org.apache.maven.lifecycle.internal.LifecycleStarter lifecycle, SelectionOutput output) {
        if ("NONE".equals(output.getStatus())) return;
        var request = org.apache.maven.execution.DefaultMavenExecutionRequest.copy(session.getRequest());
        request.setGoals(List.of("verify"));
        request.setStartTime(session.getRequest().getStartTime());
        var result = new org.apache.maven.execution.DefaultMavenExecutionResult();
        var execution = new MavenSession(session.getContainer(), session.getRepositorySession(), request, result);
        execution.setProjects(projects); execution.setAllProjects(session.getAllProjects());
        execution.setProjectDependencyGraph(session.getProjectDependencyGraph()); execution.setProjectMap(session.getProjectMap());
        execution.setCurrentProject(session.getCurrentProject());
        lifecycle.execute(execution);
        if (result.hasExceptions()) throw new IllegalStateException("Selected Maven execution failed", result.getExceptions().get(0));
    }

    private static Xpp3Dom copy(Object value) { return value instanceof Xpp3Dom xml ? new Xpp3Dom(xml) : new Xpp3Dom("configuration"); }
    private static void pin(Xpp3Dom config, String pattern) {
        for (var entry : Map.of("test", pattern, "failIfNoSpecifiedTests", "false").entrySet()) {
            Xpp3Dom value = config.getChild(entry.getKey());
            if (value == null) { value = new Xpp3Dom(entry.getKey()); config.addChild(value); }
            value.setValue(entry.getValue());
        }
    }
}
