// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
import org.gradle.testkit.runner.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sap.oss.smarttestpicker.coverage.ExecutableTestSharder;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.*;

/** Mapping must preserve ownership when Gradle schedules different projects concurrently. */
class GradleParallelMappingFunctionalTest {
    @TempDir Path temporary;
    private static final String INVENTORY = "generateGradleExecutableHeadTestInventory";
    private static final String MAPPING = "generateSmartTestMapping";
    private static final Set<ExecutableTestIdentity> EXPECTED = Set.of(identity("a", "selected"), identity("b", "selected"));
    private int invocation;

    @org.junit.jupiter.api.Test
    void collectorRuntimeRetainsDirectoryResourcesAndClasspathOrder() throws Exception {
        Path root = fixture("JACOCO");
        write(root, "first-runtime/collector-order.txt", "first");
        write(root, "second-runtime/collector-order.txt", "second");
        Files.writeString(root.resolve("build.gradle"), "\ndependencies { stpJacocoCollector 'com.sap.oss.smart-test-picker:smart-test-picker-core:"
                + System.getProperty("stp.test.version") + "'; stpJacocoCollector files('first-runtime', 'second-runtime') }\n", StandardOpenOption.APPEND);
        for (String owner : List.of("a", "b")) {
            Path source = root.resolve(owner + "/src/test/java/example/SameTest.java");
            Files.writeString(source, Files.readString(source).replace("@Test void selected() throws Exception {", """
                    @Test void selected() throws Exception {
                        try (var resource = SameTest.class.getClassLoader().getResourceAsStream("collector-order.txt")) {
                            assertNotNull(resource);
                            assertEquals("first", new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                        }
                    """));
        }
        inventoryAndAssignment(root, false);
        fresh(mapping(root, false, false));
        var serial = inspectAndJoin(root);
        fresh(mapping(root, true, false));
        assertEquals(serial, inspectAndJoin(root));
    }

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void serialMappingPreservesExactOwners(String collector) throws Exception {
        Path root = fixture(collector);
        inventoryAndAssignment(root, false);
        fresh(mapping(root, false, false));
        inspectAndJoin(root);
    }

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void threeParallelMappingsEqualSerialReferenceWithOverlappingTestTasks(String collector) throws Exception {
        Path root = fixture(collector);
        var inventory = inventoryAndAssignment(root, false);
        fresh(mapping(root, false, false));
        var reference = inspectAndJoin(root);
        boolean overlap = false;
        for (int run = 0; run < 3; run++) {
            assertEquals(inventory, inventoryAndAssignment(root, true));
            fresh(mapping(root, true, false));
            assertEquals(reference, inspectAndJoin(root), "Every owner, descriptor, outcome and setup dependency must be unchanged");
            overlap |= overlaps(root);
        }
        assertTrue(overlap, "Independent original Test tasks must actually overlap in a parallel run");
        assertEquals(4, Files.readAllLines(root.resolve("a/build/bodies.txt")).size());
        assertEquals(4, Files.readAllLines(root.resolve("b/build/bodies.txt")).size());
    }

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void parallelConfigurationCacheReuseStillExecutesFreshTests(String collector) throws Exception {
        Path root = fixture(collector);
        inventoryAndAssignment(root, false);
        var first = run(root, false, true, true, INVENTORY, MAPPING);
        fresh(first);
        var reference = inspectAndJoin(root);
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        var second = run(root, false, true, true, INVENTORY, MAPPING);
        fresh(second);
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertEquals(reference, inspectAndJoin(root));
        assertEquals(2, Files.readAllLines(root.resolve("a/build/bodies.txt")).size());
        assertEquals(2, Files.readAllLines(root.resolve("b/build/bodies.txt")).size());
    }

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void invalidAssignmentRejectsAllTargetsBeforeTestsAndRemovesStaleAggregate(String collector) throws Exception {
        Path root = fixture(collector);
        inventoryAndAssignment(root, false);
        fresh(mapping(root, false, false));
        inspectAndJoin(root);
        writeAssignment(root, Set.of(identity("a", "selected"), identity("b", "filteredOut")));
        var failed = mapping(root, true, true);
        assertTrue(failed.getOutput().contains(":b:test"), failed.getOutput());
        assertTrue(failed.getOutput().contains("outside its effective test selection") && failed.getOutput().contains("filteredOut"), failed.getOutput());
        assertNull(failed.task(":a:test")); assertNull(failed.task(":b:test"));
        assertFalse(Files.exists(aggregate(root)), "A rejected assignment must not leave the preceding accepted aggregate");
        assertEquals(1, Files.readAllLines(root.resolve("a/build/bodies.txt")).size());
        assertEquals(1, Files.readAllLines(root.resolve("b/build/bodies.txt")).size());
    }

    @ParameterizedTest @ValueSource(strings = {"ASM", "JACOCO"})
    void failingMappedTestRemovesStaleAggregate(String collector) throws Exception {
        Path root = fixture(collector);
        inventoryAndAssignment(root, false);
        fresh(mapping(root, false, false));
        inspectAndJoin(root);
        var failed = run(root, true, true, false, MAPPING, "-Dfixture.fail=true");
        assertNotNull(failed.task(":a:test"));
        assertEquals(TaskOutcome.FAILED, failed.task(":a:test").getOutcome());
        assertTrue(failed.getOutput().contains("SameTest"), failed.getOutput());
        assertFalse(Files.exists(aggregate(root)));
    }

    private static ExecutableTestIdentity identity(String project, String method) {
        return ExecutableTestIdentity.parse("gradle::" + project + ":test::example.SameTest#" + method);
    }
    private ExecutableHeadTestInventory inventoryAndAssignment(Path root, boolean parallel) throws Exception {
        var result = run(root, false, parallel, false, INVENTORY);
        for (String owner : List.of("a", "b")) assertEquals(TaskOutcome.SUCCESS,
                result.task(":" + owner + ":generateGradleExecutableProjectInventory").getOutcome());
        var inventory = new ExecutableHeadTestInventoryCodec().read(root.resolve("build/executable-head-test-inventory.json").toFile());
        assertEquals(EXPECTED, inventory.runnableTests(), "The original filter excludes filteredOut under both targets");
        var plan = ExecutableTestSharder.shard(ExecutableTestInventory.from(new CoverageMapRevision(inventory.revision()), inventory.runnableTests()), 1);
        writeAssignment(root, plan.assignments().get(new ShardId("0")));
        return inventory;
    }
    private void writeAssignment(Path root, Set<ExecutableTestIdentity> tests) throws Exception {
        Files.write(root.resolve("assignment.json"), new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, new CoverageMapRevision(Files.readString(root.resolve("revision.txt")).trim()), new ShardId("0"), tests)));
    }
    private BuildResult mapping(Path root, boolean parallel, boolean failure) throws Exception {
        return run(root, failure, parallel, false, MAPPING);
    }
    private BuildResult run(Path root, boolean failure, boolean parallel, boolean cache, String... tasks) throws Exception {
        var args = new ArrayList<>(List.of(tasks));
        args.addAll(List.of("--stacktrace", "--info", "--max-workers=2", "--no-build-cache", "--rerun-tasks", parallel ? "--parallel" : "--no-parallel"));
        if (cache) args.addAll(List.of("--configuration-cache", "--configuration-cache-problems=fail"));
        var runner = GradleRunner.create().withProjectDir(root.toFile()).withGradleVersion("9.7.0").withArguments(args);
        var environment = new HashMap<>(System.getenv()); environment.remove("STP_MAPPING_COLLECTOR");
        runner.withEnvironment(environment);
        BuildResult result;
        try { result = failure ? runner.buildAndFail() : runner.build(); }
        catch (UnexpectedBuildFailure problem) { record(root, args, problem.getBuildResult()); throw problem; }
        record(root, args, result);
        return result;
    }
    private void record(Path root, List<String> args, BuildResult result) throws Exception {
        Files.writeString(root.resolve("evidence/run-" + (++invocation) + ".log"), args + "\n" + result.getOutput());
        System.out.println("PARALLEL_FIXTURE " + root + " " + args);
        for (var task : result.getTasks()) System.out.println(task.getPath() + " " + task.getOutcome());
    }
    private static void fresh(BuildResult result) {
        assertTrue(result.getOutput().contains("Using 2 worker leases"), result.getOutput());
        for (String task : List.of(":a:test", ":b:test", ":aggregateGradleExecutableCoverage")) {
            assertNotNull(result.task(task), task); assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome(), task);
        }
    }
    private static Path aggregate(Path root) { return root.resolve("build/stp/executable-fragment.json"); }
    private ExecutableCoverageFragment inspectAndJoin(Path root) throws Exception {
        var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(aggregate(root)));
        assertTrue(fragment.collectionCompleted()); assertEquals(EXPECTED, fragment.tests().keySet()); assertTrue(fragment.unmapped().isEmpty());
        for (String owner : List.of("a", "b")) {
            var classes = new TreeSet<>(Set.of("example." + owner + ".Marker"));
            var methods = new TreeSet<>(Set.of(new MethodIdentity("example." + owner + ".Marker", "value", "()I")));
            if (owner.equals("a")) { classes.add("example.shared.Shared"); methods.add(new MethodIdentity("example.shared.Shared", "value", "()I")); }
            assertEquals(new TestCoverage(classes, methods, TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE), fragment.tests().get(identity(owner, "selected")));
            var scopes = fragment.setupScopes().stream().filter(s -> s.owner().equals(identity(owner, "selected").target())).toList();
            assertFalse(scopes.isEmpty(), "Setup coverage must not be lost for " + owner);
            Set<String> setupClasses = new TreeSet<>(); scopes.forEach(s -> setupClasses.addAll(s.coveredClasses()));
            assertEquals(Set.of("example." + owner + ".SetupMarker"), setupClasses, "Setup hits must stay with their target");
            var report = root.resolve(owner + "/build/test-results/test/TEST-example.SameTest.xml");
            var xml = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.toFile());
            var cases = xml.getElementsByTagName("testcase"); assertEquals(1, cases.getLength());
            var test = (org.w3c.dom.Element) cases.item(0); assertEquals("selected()", test.getAttribute("name"));
            assertEquals("example.SameTest", test.getAttribute("classname"));
        }
        Path pairs = Files.createDirectories(root.resolve("evidence/pairs"));
        Files.copy(root.resolve("assignment.json"), pairs.resolve("tests-0.json"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(aggregate(root), pairs.resolve("fragment-0.json"), StandardCopyOption.REPLACE_EXISTING);
        Path mapFile = root.resolve("evidence/map.json.gz");
        command(root, Path.of(System.getProperty("java.home"), "bin/java").toString(), "-jar", System.getProperty("stp.test.cli.jar"),
                "join-fragments", "--dir", pairs.toString(), "--expected-shards", "1", "--output", mapFile.toString());
        var map = new ExecutableCoverageMapCodec().read(mapFile);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState()); assertTrue(map.completeness().isComplete());
        assertEquals(fragment.tests(), map.tests()); assertEquals(fragment.setupScopes(), map.setupScopes()); assertEquals(fragment.unmapped(), map.unmapped());
        String loaded = Files.readString(root.resolve("evidence/plugin-origin.txt")).trim();
        Path actual = Path.of(java.net.URI.create(loaded));
        String version = System.getProperty("stp.test.version");
        Path publication = Path.of(System.getProperty("stp.test.maven.repository"),
                "com/sap/oss/smart-test-picker/smart-test-picker", version);
        String artifactVersion = version;
        if (version.endsWith("-SNAPSHOT")) {
            var metadata = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(publication.resolve("maven-metadata.xml").toFile());
            var snapshots = metadata.getElementsByTagName("snapshotVersion");
            var jarVersions = new ArrayList<String>();
            for (int i = 0; i < snapshots.getLength(); i++) {
                var snapshot = (org.w3c.dom.Element) snapshots.item(i);
                if ("jar".equals(snapshot.getElementsByTagName("extension").item(0).getTextContent())
                        && snapshot.getElementsByTagName("classifier").getLength() == 0) {
                    jarVersions.add(snapshot.getElementsByTagName("value").item(0).getTextContent());
                }
            }
            assertEquals(1, jarVersions.size(), "Publication metadata must identify exactly one unclassified plugin JAR");
            artifactVersion = jarVersions.get(0);
        }
        Path expected = publication.resolve("smart-test-picker-" + artifactVersion + ".jar");
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(expected)), MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(actual)), "TestKit must load the current packaged plugin");
        return fragment;
    }
    private boolean overlaps(Path root) throws Exception {
        long aStart = Long.parseLong(Files.readString(root.resolve("a/build/start.txt"))), aEnd = Long.parseLong(Files.readString(root.resolve("a/build/end.txt")));
        long bStart = Long.parseLong(Files.readString(root.resolve("b/build/start.txt"))), bEnd = Long.parseLong(Files.readString(root.resolve("b/build/end.txt")));
        boolean overlaps = Math.max(aStart, bStart) < Math.min(aEnd, bEnd);
        Files.writeString(root.resolve("evidence/timing-" + invocation + ".txt"), "a=" + aStart + "," + aEnd + "\nb=" + bStart + "," + bEnd + "\noverlap=" + overlaps);
        return overlaps;
    }
    private Path fixture(String collector) throws Exception {
        Path root = Files.createDirectories(temporary.resolve(collector)); Files.createDirectories(root.resolve("evidence"));
        String repository = Path.of(System.getProperty("stp.test.maven.repository")).toUri().toString();
        write(root, "settings.gradle", "pluginManagement { repositories { maven { url='" + repository + "' }; mavenCentral() } }\nrootProject.name='parallel-mapping'\ninclude 'a', 'b', 'shared'\n");
        write(root, ".gitignore", "build/\n.gradle/\nevidence/\nassignment.json\nrevision.txt\n");
        write(root, "build.gradle", """
                plugins { id 'com.sap.oss.smart-test-picker' version '%s' }
                allprojects { repositories { maven { url='%s' }; mavenCentral() } }
                subprojects { apply plugin: 'java' }
                configure([project(':a'), project(':b')]) {
                    apply plugin: 'jacoco'
                    dependencies {
                        testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'
                        testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.11.3'
                    }
                    test {
                        useJUnitPlatform()
                        filter { excludeTestsMatching '*.filteredOut' }
                        systemProperty 'fixture.fail', providers.systemProperty('fixture.fail').orElse('false').get()
                        def start = layout.buildDirectory.file('start.txt').get().asFile
                        def end = layout.buildDirectory.file('end.txt').get().asFile
                        doFirst { start.parentFile.mkdirs(); start.text = System.nanoTime().toString() }
                        doLast { end.text = System.nanoTime().toString() }
                    }
                }
                project(':a') { dependencies { implementation project(':shared') } }
                smartTestPicker {
                    coverageCollector = '%s'
                    revision = providers.fileContents(layout.projectDirectory.file('revision.txt')).asText.map { it.trim() }
                    shardId = '0'; executableAssignmentFile = 'assignment.json'; mappingTestTasks = [':a:test', ':b:test']
                }
                file('evidence/plugin-origin.txt').text = plugins.getPlugin('com.sap.oss.smart-test-picker').class.protectionDomain.codeSource.location.toString()
                """.formatted(System.getProperty("stp.test.version"), repository, collector));
        write(root, "shared/src/main/java/example/shared/Shared.java", "package example.shared; public class Shared { public static int value() { return 11; } }");
        for (String owner : List.of("a", "b")) {
            write(root, owner + "/src/main/java/example/" + owner + "/Marker.java", "package example." + owner + "; public class Marker { public static int value() { return " + (owner.equals("a") ? "example.shared.Shared.value()" : "22") + "; } }");
            write(root, owner + "/src/main/java/example/" + owner + "/SetupMarker.java", "package example." + owner + "; public class SetupMarker { public static int value() { return 7; } }");
            write(root, owner + "/src/test/java/example/SameTest.java", """
                    package example;
                    import org.junit.jupiter.api.*;
                    import static org.junit.jupiter.api.Assertions.*;
                    class SameTest {
                        @BeforeAll static void setup() { assertEquals(7, example.%s.SetupMarker.value()); }
                        @Test void selected() throws Exception {
                            java.nio.file.Files.writeString(java.nio.file.Path.of("build/bodies.txt"), "selected\\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                            assertEquals(%s, example.%s.Marker.value());
                            assertFalse(%s && Boolean.getBoolean("fixture.fail"), "fixture failure");
                        }
                        @Test void filteredOut() { fail("Original Test filter must remain effective"); }
                    }
                    """.formatted(owner, owner.equals("a") ? "11" : "22", owner, owner.equals("a")));
        }
        command(root, "git", "init", "-q"); command(root, "git", "config", "user.name", "Fixture"); command(root, "git", "config", "user.email", "fixture@example.invalid");
        command(root, "git", "config", "commit.gpgsign", "false"); command(root, "git", "config", "tag.gpgsign", "false");
        command(root, "git", "add", "."); command(root, "git", "commit", "-qm", "fixture");
        write(root, "revision.txt", command(root, "git", "rev-parse", "HEAD").trim()); return root;
    }
    private static void write(Path root, String file, String text) throws Exception { Path path = root.resolve(file); Files.createDirectories(path.getParent()); Files.writeString(path, text); }
    private static String command(Path root, String... args) throws Exception {
        var process = new ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes()); assertEquals(0, process.waitFor(), output); return output;
    }
}
