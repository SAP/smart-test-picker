// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;

/** Real Maven forks must publish coverage independently of the application's Gson. */
class AsmGsonIsolationIntegrationTest {
    @TempDir Path temp;
    private static final String PLUGIN = "com.sap.oss.smart-test-picker:smart-test-picker-maven:"
            + System.getProperty("smartTestPicker.version") + ":";
    private static final Set<ExecutableTestIdentity> TESTS = Set.of(
            ExecutableTestIdentity.parse("maven:.::example.ProbeTest#a"), ExecutableTestIdentity.parse("maven:.::example.ProbeTest#b"));

    @Test void mappingWithLegacyApplicationGsonMatchesConflictFreeCoverage() throws Exception {
        ExecutableCoverageFragment control = null;
        for (boolean legacy : List.of(false, true)) {
            Path root = fixture(legacy ? "legacy" : "standalone", legacy);
            var ordinary = maven(root, "test"); assertEquals(0, ordinary.exitCode(), ordinary.output());
            String observed = Files.readString(root.resolve("target/executed.txt"));
            Files.delete(root.resolve("target/executed.txt"));
            var result = mapping(root, false);
            assertEquals(0, result.exitCode(), result.output());
            assertEquals(observed, Files.readString(root.resolve("target/executed.txt")), "Both bodies and application Gson origin must be unchanged");
            var fragment = read(root.resolve("target/aggregate.json"));
            assertCoverage(fragment);
            if (control == null) control = fragment;
            else { assertEquals(control.tests(), fragment.tests()); assertEquals(control.setupScopes(), fragment.setupScopes()); }
            Path loaded = Path.of(java.net.URI.create(Files.readString(root.resolve("target/agent-origin.txt"))));
            assertArrayEquals(sha(Path.of(System.getProperty("stp.test.agent.jar"))), sha(loaded), "Mapping must consume the tested shaded agent");
            var reports = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(root.resolve("target/surefire-reports/TEST-example.ProbeTest.xml").toFile()).getDocumentElement();
            assertEquals("2", reports.getAttribute("tests")); assertEquals("0", reports.getAttribute("failures"));
            assertEquals("0", reports.getAttribute("errors")); assertEquals("0", reports.getAttribute("skipped"));
            Path pairs = Files.createDirectory(root.resolve("evidence/pairs"));
            Files.copy(root.resolve("assignment.json"), pairs.resolve("tests-0.json"));
            Files.copy(root.resolve("target/aggregate.json"), pairs.resolve("fragment-0.json"));
            Path published = root.resolve("evidence/map.json.gz");
            success(root, List.of(java(), "-jar", System.getProperty("stp.test.cli.jar"), "join-fragments", "--dir", pairs.toString(),
                    "--expected-shards", "1", "--output", published.toString()));
            var map = new ExecutableCoverageMapCodec().read(published);
            assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState()); assertTrue(map.completeness().isComplete());
            assertEquals(fragment.tests(), map.tests()); assertTrue(map.unmapped().isEmpty());
        }
    }

    @Test void completedTestsWithoutFragmentCannotReusePreviousAggregate() throws Exception {
        Path root = fixture("missing-fragment", false);
        var first = mapping(root, false); assertEquals(0, first.exitCode(), first.output());
        assertCoverage(read(root.resolve("target/aggregate.json")));
        Files.delete(root.resolve("target/executed.txt"));
        var failed = mapping(root, true);
        assertNotEquals(0, failed.exitCode(), failed.output());
        assertTrue(failed.output().contains("Missing ASM coverage fragment for maven:."), failed.output());
        assertEquals(Set.of("a:none", "b:none"), new HashSet<>(Files.readAllLines(root.resolve("target/executed.txt"))));
        assertFalse(Files.exists(root.resolve("target/aggregate.json")), "Previously accepted aggregate must not survive");
        assertFalse(Files.exists(root.resolve("target/aggregate-evidence.json")));
        assertFalse(Files.exists(root.resolve("target/stp/coverage-fragment-v3.json")));
    }

    private static byte[] sha(Path file) throws Exception { return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)); }
    private static String java() { return Path.of(System.getProperty("java.home"), "bin", "java").toString(); }
    private static ExecutableCoverageFragment read(Path file) throws Exception { return new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(file)); }
    private static void assertCoverage(ExecutableCoverageFragment fragment) {
        assertTrue(fragment.collectionCompleted()); assertEquals(TESTS, fragment.tests().keySet()); assertTrue(fragment.unmapped().isEmpty());
        for (var identity : TESTS) {
            String owner = "example.production." + identity.test().methodName().toUpperCase(Locale.ROOT);
            assertEquals(new TestCoverage(Set.of(owner), Set.of(new MethodIdentity(owner, "marker", "()I")),
                    TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE), fragment.tests().get(identity));
        }
    }
    private ReactorHeadTestInventoryMojoIntegrationTest.Result mapping(Path root, boolean drop) throws Exception {
        var args = new ArrayList<>(List.of(PLUGIN + "prepare-reactor-executable-mapping", "verify", PLUGIN + "aggregate-reactor-coverage-fragment",
                "-DsmartTestPicker.testsFile=" + root.resolve("assignment.json"), "-DsmartTestPicker.revision=" + Files.readString(root.resolve("evidence/revision.txt")),
                "-DsmartTestPicker.shardId=0", "-DsmartTestPicker.coverageCollector=ASM", "-DsmartTestPicker.fragmentOutput=" + root.resolve("target/aggregate.json"),
                "-DsmartTestPicker.evidenceOutput=" + root.resolve("target/aggregate-evidence.json")));
        if (drop) args.add("-Dfixture.dropFragment=true");
        return maven(root, args.toArray(String[]::new));
    }
    private ReactorHeadTestInventoryMojoIntegrationTest.Result maven(Path root, String... args) throws Exception {
        var result = ReactorHeadTestInventoryMojoIntegrationTest.maven(root, args);
        Files.writeString(root.resolve("evidence/maven-" + UUID.randomUUID() + ".log"), List.of(args) + "\nexit=" + result.exitCode() + "\n" + result.output());
        return result;
    }
    private static void write(Path root, String name, String content) throws Exception {
        Path file = root.resolve(name); Files.createDirectories(file.getParent()); Files.writeString(file, content);
    }
    private static String success(Path root, List<String> command) throws Exception {
        Path log = root.resolve("evidence/command-" + UUID.randomUUID() + ".log");
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(90, java.util.concurrent.TimeUnit.SECONDS), "Command timed out: " + command);
        String output = Files.readString(log); assertEquals(0, process.exitValue(), output); return output.trim();
    }
    private Path fixture(String name, boolean legacy) throws Exception {
        Path root = Files.createDirectories(temp.resolve(name)); Files.createDirectories(root.resolve("evidence"));
        write(root, ".gitignore", "target/\nevidence/\n.stp/\nassignment.json\nfunctional-test-settings.xml\n");
        write(root, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
                <groupId>example</groupId><artifactId>gson-application</artifactId><version>1</version>
                <properties><maven.compiler.release>17</maven.compiler.release></properties>
                <dependencies><dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.9.3</version><scope>test</scope></dependency>%s</dependencies>
                <build><plugins>
                  <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version></plugin>
                  <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.6</version><configuration><forkCount>1</forkCount><reuseForks>true</reuseForks></configuration></plugin>
                  <plugin><groupId>com.sap.oss.smart-test-picker</groupId><artifactId>smart-test-picker-maven</artifactId><version>%s</version><extensions>true</extensions>
                    <executions><execution><id>fragment</id><phase>verify</phase><goals><goal>generate-coverage-fragment</goal></goals></execution></executions>
                  </plugin>
                </plugins></build>
                <profiles><profile><id>drop-fragment</id><activation><property><name>fixture.dropFragment</name></property></activation>
                  <build><plugins><plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-antrun-plugin</artifactId><version>3.1.0</version>
                    <executions><execution><phase>post-integration-test</phase><goals><goal>run</goal></goals><configuration><target>
                      <delete><fileset dir="${project.build.directory}/stp" includes="coverage-fragment-v3*.json"/></delete>
                    </target></configuration></execution></executions>
                  </plugin></plugins></build>
                </profile></profiles></project>
                """.formatted(legacy ? "<dependency><groupId>com.google.code.gson</groupId><artifactId>gson</artifactId><version>2.2.4</version></dependency>" : "", System.getProperty("smartTestPicker.version")));
        for (String type : List.of("A", "B")) write(root, "src/main/java/example/production/" + type + ".java",
                "package example.production; public class " + type + " { public static int marker() { return " + (type.equals("A") ? 11 : 22) + "; } }");
        write(root, "src/test/java/example/ProbeTest.java", """
                package example;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                class ProbeTest {
                    @Test void a() throws Exception { application("a"); assertEquals(11, example.production.A.marker()); }
                    @Test void b() throws Exception { application("b"); assertEquals(22, example.production.B.marker()); }
                    private void application(String method) throws Exception {
                        String origin = "none";
                        if (%s) {
                            Class<?> gson = Class.forName("com.google.gson.Gson");
                            origin = gson.getProtectionDomain().getCodeSource().getLocation().toString();
                            assertTrue(origin.endsWith("gson-2.2.4.jar"), origin);
                            Object instance = gson.getConstructor().newInstance();
                            String json = (String) gson.getMethod("toJson", Object.class).invoke(instance, java.util.Map.of("v", "expected"));
                            assertEquals(java.util.Map.of("v", "expected"), gson.getMethod("fromJson", String.class, Class.class).invoke(instance, json, java.util.Map.class));
                        }
                        java.nio.file.Files.writeString(java.nio.file.Path.of("target/executed.txt"), method + ":" + origin + "\\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                        try {
                            String agent = Class.forName("com.sap.oss.smarttestpicker.agent.StpAgent").getProtectionDomain().getCodeSource().getLocation().toString();
                            java.nio.file.Files.writeString(java.nio.file.Path.of("target/agent-origin.txt"), agent);
                        } catch (ClassNotFoundException plainApplication) { }
                    }
                }
                """.formatted(legacy));
        success(root, List.of("git", "init", "-q"));
        success(root, List.of("git", "config", "commit.gpgsign", "false"));
        success(root, List.of("git", "config", "tag.gpgsign", "false"));
        success(root, List.of("git", "add", "."));
        success(root, List.of("git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-qm", "fixture"));
        String revision = success(root, List.of("git", "rev-parse", "HEAD"));
        Files.writeString(root.resolve("evidence/revision.txt"), revision);
        var inventoryRun = maven(root, "process-test-classes", PLUGIN + "generate-reactor-head-test-inventory", "-DsmartTestPicker.prHeadRevision=" + revision);
        assertEquals(0, inventoryRun.exitCode(), inventoryRun.output());
        var inventory = new ExecutableHeadTestInventoryCodec().read(root.resolve(".stp/head-test-inventory.json").toFile());
        assertEquals(TESTS, inventory.runnableTests());
        Files.write(root.resolve("assignment.json"), new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(1,
                new CoverageMapRevision(revision), new ShardId("0"), inventory.runnableTests())));
        return root;
    }
}
