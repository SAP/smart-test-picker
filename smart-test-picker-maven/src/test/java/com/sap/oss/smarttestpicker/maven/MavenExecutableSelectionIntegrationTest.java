// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import static org.junit.jupiter.api.Assertions.*;
import static com.sap.oss.smarttestpicker.maven.ReactorHeadTestInventoryMojoIntegrationTest.maven;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageMapCodec;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Real reactor execution must respect the common selector's exact target ownership. */
class MavenExecutableSelectionIntegrationTest {
    @TempDir Path temporary;
    private static final String VERSION = System.getProperty("smartTestPicker.version");
    private static final String PLUGIN = "com.sap.oss.smart-test-picker:smart-test-picker-maven:" + VERSION + ":";
    private static final TestIdentity TEST = new TestIdentity("example.ServiceTest", "works");

    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource({"root-select-tests,a", "root-select-tests,b", "root-select-tests,both",
            "root-select-tests,new", "root-select-tests,unmapped", "root-select-tests,setup",
            "root-select-tests,none", "smart-test,a", "smart-test,b", "smart-test,both",
            "smart-test,new", "smart-test,unmapped", "smart-test,setup", "smart-test,none",
            "root-select-tests,qualified", "smart-test,qualified", "root-select-tests,empty-module",
            "smart-test,narrow-method", "smart-test,failsafe"})
    void executesOnlySelectedOccurrences(String goal, String scenario) throws Exception {
        assertSelectionAndExecution(goal, scenario);
    }

    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource({"root-select-tests,setup-empty", "smart-test,setup-empty",
            "root-select-tests,empty-sibling", "smart-test,empty-sibling",
            "root-select-tests,empty-no-change", "smart-test,empty-no-change"})
    void executesMandatoryEmptyCoverageOnlyForProductionChanges(String goal, String scenario) throws Exception {
        assertSelectionAndExecution(goal, scenario);
    }

    private void assertSelectionAndExecution(String goal, String scenario) throws Exception {
        Path root = fixture();
        boolean setupScenario = scenario.equals("setup") || scenario.equals("setup-empty");
        boolean siblingScenario = scenario.equals("narrow-method") || scenario.equals("empty-sibling");
        if (setupScenario || scenario.equals("empty-no-change")) {
            for (String module : List.of("a", "b")) {
                Path source = root.resolve("module-" + module + "/src/test/java/example/ServiceTest.java");
                String production = "Production" + module.toUpperCase(Locale.ROOT);
                String text = Files.readString(source).replace(
                        "org.junit.jupiter.api.Assertions.assertEquals(1, " + production + ".value());",
                        scenario.equals("setup") ? "Unrelated.value();" : "");
                if (setupScenario) text = text.replace("public class ServiceTest {", "public class ServiceTest {\n"
                        + "@org.junit.jupiter.api.BeforeAll static void setup() { org.junit.jupiter.api.Assertions.assertEquals(1, "
                        + production + ".value()); }\n");
                Files.writeString(source, text);
            }
            git(root, "add", "."); git(root, "commit", "-qm", "separate setup from per-test coverage");
        }
        if (scenario.equals("failsafe")) {
            Files.writeString(root.resolve("pom.xml"), Files.readString(root.resolve("pom.xml")).replace("</plugins>", """
                    <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-failsafe-plugin</artifactId>
                    <version>3.5.6</version><configuration><includes><include>**/*Test.java</include></includes></configuration>
                    <executions><execution><id>integration</id><goals><goal>integration-test</goal><goal>verify</goal></goals></execution></executions>
                    </plugin></plugins>
                    """));
            git(root, "add", "."); git(root, "commit", "-qm", "second provider execution");
        }
        if (siblingScenario) {
            Path source = root.resolve("module-a/src/test/java/example/ServiceTest.java");
            Files.writeString(source, Files.readString(source).replace("public class ServiceTest {",
                    "public class ServiceTest { @org.junit.jupiter.api.Test void unaffected() throws Exception { "
                            + (scenario.equals("narrow-method") ? "Unrelated.value(); " : "") + "record(\"unaffected\"); }"));
            git(root, "add", "."); git(root, "commit", "-qm", "unaffected sibling method");
        }
        if (scenario.equals("empty-module")) {
            Files.writeString(root.resolve("pom.xml"), Files.readString(root.resolve("pom.xml"))
                    .replace("</modules>", "<module>empty</module></modules>"));
            write(root, "empty/pom.xml", """
                    <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                    <parent><groupId>example</groupId><artifactId>reactor</artifactId><version>1</version></parent>
                    <artifactId>empty</artifactId></project>
                    """);
            git(root, "add", "."); git(root, "commit", "-qm", "module without tests");
        }
        String base = git(root, "rev-parse", "HEAD");
        String qualifier = scenario.equals("failsafe") ? "@failsafe@integration"
                : scenario.equals("qualified") ? "@surefire@default-test" : "";
        var a = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.MAVEN, "module-a" + qualifier), TEST);
        var b = new ExecutableTestIdentity(new ExecutionTarget(BuildTool.MAVEN, "module-b" + qualifier), TEST);
        var baseline = new TreeSet<>(scenario.equals("new") ? Set.of(a) : Set.of(a, b));
        var sibling = new ExecutableTestIdentity(a.target(), new TestIdentity(TEST.className(), "unaffected"));
        if (siblingScenario) baseline.add(sibling);
        var mapped = new TreeMap<ExecutableTestIdentity, TestCoverage>();
        baseline.forEach(id -> {
            // Empty coverage is mandatory on production changes; it cannot represent known unrelated coverage.
            boolean empty = scenario.equals("setup-empty") || scenario.equals("empty-no-change")
                    || scenario.equals("empty-sibling") && id.equals(sibling);
            boolean unrelated = scenario.equals("setup") || id.equals(sibling);
            mapped.put(id, new TestCoverage(empty ? Set.of() : Set.of(unrelated ? "example.Unrelated"
                    : id.equals(a) ? "example.ProductionA" : "example.ProductionB"),
                    Set.of(), TestOutcome.PASS, empty ? CollectionStatus.COLLECTED_EMPTY : CollectionStatus.COLLECTED_WITH_COVERAGE));
        });
        List<ExecutableUnmappedTest> unmapped = List.of();
        if (scenario.equals("unmapped")) { mapped.remove(b); unmapped = List.of(new ExecutableUnmappedTest(b, UnmappedReason.FAILED)); }
        List<SetupScope> setup = setupScenario ? List.of(new SetupScope("setup-a", SetupScopeType.CONTAINER,
                Set.of("example.ProductionA"), Set.of(new TestContainer(TEST.className())), a.target()),
                new SetupScope("setup-b", SetupScopeType.CONTAINER,
                        Set.of("example.ProductionB"), Set.of(new TestContainer(TEST.className())), b.target())) : List.of();
        ShardId shard = new ShardId("one");
        var complete = new ExecutableCompleteness(baseline, baseline, Set.of(shard), Set.of(shard),
                Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        var map = new ExecutableCoverageMap(3, new CoverageMapRevision(base), Instant.EPOCH,
                new GeneratorProvenance("test", "test", "test", "17"), mapped, unmapped, setup, complete,
                new MapStatistics(baseline.size(), mapped.size(), unmapped.size(), setup.size(), 0, 0), CoverageMapLifecycleState.PUBLISHED, null);
        for (String module : List.of("a", "b")) {
            if (scenario.equals(module) || scenario.equals("both") || Set.of("setup", "setup-empty", "empty-sibling", "qualified", "empty-module", "narrow-method").contains(scenario) && module.equals("a")
                    || scenario.equals("failsafe") && module.equals("b")) {
                Path source = root.resolve("module-" + module + "/src/main/java/example/Production" + module.toUpperCase(Locale.ROOT) + ".java");
                Files.writeString(source, Files.readString(source).replace("return 1", "return Math.abs(-1)"));
            }
        }
        git(root, "add", "."); git(root, "commit", "--allow-empty", "-qm", "head");
        String head = git(root, "rev-parse", "HEAD");
        Files.createDirectories(root.resolve("target"));
        new ExecutableCoverageMapCodec().write(map, root.resolve("target/test-coverage-map.json"));
        List<String> args = new ArrayList<>(List.of("test-compile", PLUGIN + goal,
                "-DsmartTestPicker.integrationRevision=" + base, "-DsmartTestPicker.prBaseRevision=" + base,
                "-DsmartTestPicker.prHeadRevision=" + head));
        if (!goal.equals("smart-test")) args.add("test");
        if (scenario.equals("qualified")) args.addAll(List.of("-DsmartTestPicker.executionType=surefire",
                "-DsmartTestPicker.executionId=default-test"));
        if (scenario.equals("failsafe")) args.addAll(List.of("-DsmartTestPicker.executionType=failsafe",
                "-DsmartTestPicker.executionId=integration"));
        var result = maven(root, args.toArray(String[]::new));
        assertEquals(0, result.exitCode(), result.output());
        Set<String> expected = switch (scenario) {
            case "a", "setup", "qualified", "empty-module", "narrow-method" -> Set.of(a.toString());
            case "b", "new", "unmapped", "failsafe" -> Set.of(b.toString());
            case "both" -> Set.of(a.toString(), b.toString());
            case "setup-empty" -> Set.of(a.toString(), b.toString());
            case "empty-sibling" -> Set.of(a.toString(), sibling.toString());
            default -> Set.of();
        };
        var selected = JsonParser.parseString(Files.readString(root.resolve("target/selected-tests.json"))).getAsJsonObject();
        assertEquals(expected.isEmpty() ? "NONE" : "SELECTED", selected.get("status").getAsString());
        assertEquals(expected.stream().sorted().toList(), java.util.stream.StreamSupport.stream(
                selected.getAsJsonArray("selectedExecutableTests").spliterator(), false).map(value -> value.getAsString()).toList());
        Set<String> executed = new TreeSet<>();
        int executionCount = 0;
        for (var identity : List.of(a, b)) {
            Path marker = root.resolve(identity.target().targetId().split("@")[0] + "/target/executed.txt");
            if (Files.exists(marker)) for (String method : Files.readAllLines(marker)) {
                executed.add(identity.target() + "::example.ServiceTest#" + method);
                executionCount++;
            }
        }
        assertEquals(expected, executed, result.output());
        assertEquals(expected.size(), executionCount, "No selected method may execute in another provider as well\n" + result.output());
    }

    private Path fixture() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("reactor"));
        write(root, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                <groupId>example</groupId><artifactId>reactor</artifactId><version>1</version><packaging>pom</packaging>
                <modules><module>module-a</module><module>module-b</module></modules>
                <properties><maven.compiler.release>17</maven.compiler.release></properties>
                <dependencies><dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId>
                <version>5.9.3</version><scope>test</scope></dependency></dependencies>
                <build><plugins>
                <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version></plugin>
                <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version>
                <configuration><includes><include>**/*Test.java</include></includes><failIfNoSpecifiedTests>true</failIfNoSpecifiedTests></configuration></plugin>
                <plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId><version>%s</version></plugin>
                </plugins></build></project>
                """.formatted(VERSION));
        for (String module : List.of("a", "b")) {
            write(root, "module-" + module + "/pom.xml", """
                    <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                    <parent><groupId>example</groupId><artifactId>reactor</artifactId><version>1</version></parent>
                    <artifactId>module-%s</artifactId></project>
                    """.formatted(module));
            String production = "Production" + module.toUpperCase(Locale.ROOT);
            write(root, "module-" + module + "/src/main/java/example/" + production + ".java",
                    "package example; public class " + production + " { public static int value() { return 1; } }");
            write(root, "module-" + module + "/src/main/java/example/Unrelated.java",
                    "package example; public class Unrelated { public static int value() { return 2; } }");
            write(root, "module-" + module + "/src/test/java/example/ServiceTest.java", """
                    package example;
                    public class ServiceTest {
                        @org.junit.jupiter.api.Test void works() throws Exception {
                            org.junit.jupiter.api.Assertions.assertEquals(1, %s.value());
                            record("works");
                        }
                        static void record(String name) throws Exception {
                            java.nio.file.Files.writeString(java.nio.file.Path.of("target/executed.txt"), name + "\\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                        }
                    }
                    """.formatted(production));
        }
        write(root, ".gitignore", "**/target/\nfunctional-test-settings.xml\n");
        git(root, "init", "-q"); git(root, "config", "user.name", "Test"); git(root, "config", "user.email", "test@example.invalid");
        git(root, "config", "commit.gpgsign", "false"); git(root, "config", "tag.gpgsign", "false");
        git(root, "add", "."); git(root, "commit", "-qm", "base");
        return root;
    }
    private static void write(Path root, String file, String text) throws Exception {
        Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text);
    }
    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), text); return text.trim();
    }
}
