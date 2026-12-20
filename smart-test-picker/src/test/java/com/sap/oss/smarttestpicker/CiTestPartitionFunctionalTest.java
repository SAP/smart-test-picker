// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.parsers.DocumentBuilderFactory;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CiTestPartitionFunctionalTest {
    private static final List<String> MODULES = List.of("smart-test-picker", "smart-test-picker-maven",
            "smart-test-picker-common", "smart-test-picker-core", "smart-test-picker-cli",
            "stp-runtime", "stp-junit-adapter", "stp-agent");
    @TempDir Path root;

    @Test void workflowSchedulesEveryPartitionOnceOnBothJdksWithoutASecondPrRun() throws Exception {
        Path source = Path.of(System.getProperty("stp.test.source.root"));
        String ci = Files.readString(source.resolve(".github/workflows/ci.yml"));
        var rows = java.util.regex.Pattern.compile("\\{id: ([\\w.-]+), group: ([\\w-]+), version: '([^']*)'\\}").matcher(ci);
        Set<String> partitions = new TreeSet<>();
        Set<String> names = new TreeSet<>();
        while (rows.find()) {
            assertTrue(names.add(rows.group(1)), "Artifact names must be distinct");
            assertTrue(partitions.add(rows.group(2) + ":" + rows.group(3)), "Duplicate CI partition");
        }
        assertEquals(Set.of("small:", "gradle:", "maven:", "maven-reactor:",
                "gradle-inventory:8.14", "gradle-inventory:9.5.1", "gradle-inventory:9.7.1", "gradle-inventory:9.9.1",
                "maven-inventory:3.2.5", "maven-inventory:3.5.6", "maven-inventory:3.6.1"), partitions);
        assertEquals(2, ci.lines().filter(line -> line.trim().equals("java: ['17', '21']")).count(),
                "Both artifact and test matrices must run on both JDKs");
        assertTrue(ci.contains("needs: [artifacts, tests]"));
        String release = Files.readString(source.resolve(".github/workflows/release.yml"));
        assertFalse(release.contains("pull_request:"));
        assertTrue(release.contains("uses: ./.github/workflows/ci.yml"));
    }

    @Test void releaseVerificationAndStagingRequireManualDispatchOnMain() throws Exception {
        Path source = Path.of(System.getProperty("stp.test.source.root"));
        String release = Files.readString(source.resolve(".github/workflows/release.yml"));
        assertTrue(release.contains("  workflow_dispatch:"));
        assertFalse(release.contains("  push:"));
        assertFalse(release.contains("  pull_request:"));
        for (String job : List.of("verify", "stage")) {
            assertTrue(release.contains("  " + job + ":\n"
                    + "    if: github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'\n"),
                    job + " must not run outside a manual dispatch on main");
        }
    }

    @Test void partitionsExecuteEveryTestExactlyOnceAndKeepNonMatrixCases() throws Exception {
        fixture();
        Set<String> all = reported(run("test"));
        Set<String> partitioned = new TreeSet<>();
        for (String[] partition : List.of(new String[] {"small", ""}, new String[] {"gradle", ""},
                new String[] {"gradle-inventory", "8.14"}, new String[] {"maven", ""},
                new String[] {"maven-reactor", ""}, new String[] {"maven-inventory", "3.5.6"})) {
            var result = run("ciTest", "-PciGroup=" + partition[0], "-PciMatrixVersion=" + partition[1]);
            var tests = reported(result);
            assertFalse(tests.isEmpty(), partition[0]);
            tests.forEach(test -> assertTrue(partitioned.add(test), "Duplicate: " + test));
            if (partition[0].endsWith("inventory")) {
                String module = partition[0].startsWith("gradle") ? "smart-test-picker" : "smart-test-picker-maven";
                assertEquals(partition[1], Files.readString(root.resolve(module + "/observed-version.txt")));
            }
        }
        assertEquals(all, partitioned, "Partitions must neither lose nor duplicate ordinary tests");
    }

    @Test void ciTestsAlwaysExecuteButOrdinaryTestsKeepUpToDateBehavior() throws Exception {
        fixture();
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = run("ciTest", "-PciGroup=maven-reactor", "--build-cache");
            assertEquals(TaskOutcome.SUCCESS, result.task(":smart-test-picker-maven:test").getOutcome());
        }
        run(":smart-test-picker-maven:test", "--build-cache");
        var repeat = run(":smart-test-picker-maven:test", "--build-cache");
        assertEquals(TaskOutcome.UP_TO_DATE, repeat.task(":smart-test-picker-maven:test").getOutcome());
        // Remove the test output after populating the cache: a CI rerun must still execute.
        Path results = root.resolve("smart-test-picker-maven/build/test-results/test");
        try (var files = Files.walk(results)) {
            for (Path path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
        var restored = run("ciTest", "-PciGroup=maven-reactor", "--build-cache");
        assertEquals(TaskOutcome.SUCCESS, restored.task(":smart-test-picker-maven:test").getOutcome());
    }

    @Test void invalidPartitionsFailInsteadOfSilentlyRunningNothing() throws Exception {
        fixture();
        for (String[] arguments : List.of(new String[] {"ciTest"},
                new String[] {"ciTest", "-PciGroup=unknown"},
                new String[] {"ciTest", "-PciGroup=gradle-inventory"},
                new String[] {"ciTest", "-PciGroup=maven-inventory", "-PciMatrixVersion=unknown"},
                new String[] {"ciTest", "-PciGroup=small", "-PciMatrixVersion=8.14"})) {
            var failure = runner(arguments).buildAndFail();
            assertTrue(failure.getOutput().contains("ciGroup") || failure.getOutput().contains("ciMatrixVersion"));
            assertTrue(failure.getTasks().stream().noneMatch(task -> task.getPath().endsWith(":test")));
        }
    }

    private void fixture() throws Exception {
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'ci-partition-fixture'\ninclude "
                + MODULES.stream().map(module -> "'" + module + "'").collect(java.util.stream.Collectors.joining(",")));
        Files.copy(Path.of(System.getProperty("stp.test.source.root"), "gradle", "ci-tests.gradle"), root.resolve("ci-tests.gradle"));
        Files.writeString(root.resolve("build.gradle"), """
                subprojects {
                    apply plugin: 'java'
                    repositories { mavenCentral() }
                    dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.9.3' }
                    test { useJUnitPlatform() }
                }
                apply from: 'ci-tests.gradle'
                """);
        for (String module : MODULES) writeTest(module, "com.sap.oss.smarttestpicker.OtherTest", "ordinary");
        writeTest("smart-test-picker", "com.sap.oss.smarttestpicker.GradleInventoryFiltersFunctionalTest",
                "inventoryEqualsNormalExecution", "nonMatrixScenario");
        writeTest("smart-test-picker-maven", "com.sap.oss.smarttestpicker.maven.MavenInventoryFiltersIntegrationTest",
                "inventoryEqualsOrdinaryProvider", "unsupportedSelectionFailsWithoutPartialInventory",
                "preparedMappingRunsExactlyAssignment", "providerOnlyEnginesRejectWithoutPartialInventory",
                "preparedMappingDoesNotWidenAnOverloadedMethodAssignment", "preparedMappingAcceptsAllOverloads",
                "nonMatrixScenario");
        writeTest("smart-test-picker-maven", "com.sap.oss.smarttestpicker.maven.ReactorHeadTestInventoryMojoIntegrationTest", "reactor");
    }

    private void writeTest(String module, String name, String... methods) throws Exception {
        Path file = root.resolve(module + "/src/test/java/" + name.replace('.', '/') + ".java");
        Files.createDirectories(file.getParent());
        int separator = name.lastIndexOf('.');
        StringBuilder text = new StringBuilder("package " + name.substring(0, separator) + "; class " + name.substring(separator + 1) + " {");
        for (String method : methods) text.append("@org.junit.jupiter.api.Test void ").append(method).append("() throws Exception {")
                .append("java.nio.file.Files.writeString(java.nio.file.Path.of(\"observed-version.txt\"), ")
                .append("System.getProperty(\"stp.test.gradleVersion\", System.getProperty(\"stp.test.providerVersion\", \"all\"))); }");
        Files.writeString(file, text.append('}').toString());
    }

    private BuildResult run(String... arguments) { return runner(arguments).build(); }

    private GradleRunner runner(String... arguments) {
        var options = new ArrayList<>(List.of(arguments));
        options.addAll(List.of("--max-workers=2", "--console=plain", "--stacktrace"));
        return GradleRunner.create().withProjectDir(root.toFile()).withArguments(options);
    }

    private Set<String> reported(BuildResult result) throws Exception {
        Set<String> tests = new TreeSet<>();
        var parser = DocumentBuilderFactory.newInstance();
        parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        for (var task : result.getTasks()) {
            if (!task.getPath().endsWith(":test")) continue;
            String module = task.getPath().split(":")[1];
            try (var files = Files.list(root.resolve(module + "/build/test-results/test"))) {
                for (Path file : files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                    var cases = parser.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("testcase");
                    for (int index = 0; index < cases.getLength(); index++) {
                        var test = (org.w3c.dom.Element) cases.item(index);
                        assertTrue(tests.add(module + ":" + test.getAttribute("classname") + "#" + test.getAttribute("name")));
                    }
                }
            }
        }
        return tests;
    }
}
