// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;

/** Exercises the shaded artifact in child JVMs without the harness classpath. */
class AgentGsonIsolationTest {
    @TempDir Path temp;
    private static final String PRIVATE_GSON = "com/sap/oss/smarttestpicker/internal/gson/";
    private static Path agent() { return Path.of(System.getProperty("stp.agent.jar")); }
    private static Path legacy() { return Path.of(System.getProperty("stp.fixture.gson.jar")); }
    private static String java() { return Path.of(System.getProperty("java.home"), "bin", "java").toString(); }

    @Test void applicationKeepsLegacyGsonAndCoverageMatchesStandaloneAgent() throws Exception {
        Path classes = compile();
        Run plain = fork(classes, "plain", true, false);
        assertEquals(0, plain.exit(), plain.output());
        assertTrue(plain.output().contains("JSON_ROUND_TRIP_OK"), plain.output());
        Run conflicting = fork(classes, "agent", true, true);
        assertEquals(0, conflicting.exit(), conflicting.output());
        assertEquals(origin(plain.output()), origin(conflicting.output()), "Agent must not replace application Gson");
        assertTrue(origin(plain.output()).contains(legacy().toUri().toURL().toString()), plain.output());
        assertTrue(conflicting.output().contains("JSON_ROUND_TRIP_OK"), conflicting.output());
        assertTrue(conflicting.output().contains("BODY_a") && conflicting.output().contains("BODY_b"), conflicting.output());
        var fragment = verifyAndJoin(conflicting);
        Run standalone = fork(classes, "standalone", false, true);
        assertEquals(0, standalone.exit(), standalone.output());
        assertEquals(fragment, verifyAndJoin(standalone), "Application dependency must not change any coverage or outcome");
    }

    @Test void standaloneAgentDoesNotExposeOriginalGsonPackage() throws Exception {
        Run result = fork(compile(), "standalone", false, true);
        assertEquals(0, result.exit(), result.output());
        assertTrue(result.output().contains("APPLICATION_GSON_ABSENT"), result.output());
        verifyAndJoin(result);
    }

    @Test void shadedJarKeepsGsonPrivateAndRewritesBundledCodecCalls() throws Exception {
        try (JarFile jar = new JarFile(agent().toFile())) {
            assertNotNull(jar.getEntry(PRIVATE_GSON + "Gson.class"));
            assertNotNull(jar.getEntry(PRIVATE_GSON + "JsonParser.class"));
            assertTrue(jar.stream().noneMatch(entry -> entry.getName().endsWith(".class")
                    && (entry.getName().startsWith("com/google/gson/")
                    || entry.getName().matches("META-INF/versions/[0-9]+/com/google/gson/.*"))));
            Set<String> calls = new TreeSet<>();
            try (var bytes = jar.getInputStream(jar.getEntry(
                    "com/sap/oss/smarttestpicker/coverage/serialization/ExecutableCoverageFragmentCodec.class"))) {
                new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf) {
                                if (name.equals("parseString")) calls.add(owner);
                            }
                        };
                    }
                }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            }
            assertEquals(Set.of(PRIVATE_GSON + "JsonParser"), calls);
            assertEquals("com.sap.oss.smarttestpicker.agent.StpAgent", jar.getManifest().getMainAttributes().getValue("Premain-Class"));
            assertNotNull(jar.getEntry("META-INF/services/org.junit.platform.launcher.TestExecutionListener"));
            assertNotNull(jar.getEntry("com/sap/oss/smarttestpicker/internal/asm/ClassReader.class"));
        }
    }

    private ExecutableCoverageFragment verifyAndJoin(Run run) throws Exception {
        Path fragmentPath = run.directory().resolve("fragment.json");
        assertTrue(Files.isRegularFile(fragmentPath), "Bodies completed but fragment missing:\n" + run.output());
        assertFalse(run.output().contains("failed to write coverage fragment"), run.output());
        var fragment = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragmentPath));
        assertTrue(fragment.collectionCompleted()); assertTrue(fragment.unmapped().isEmpty()); assertTrue(fragment.setupScopes().isEmpty());
        Set<ExecutableTestIdentity> expected = Set.of(ExecutableTestIdentity.parse("ant:probe::example.ProbeTests#a"),
                ExecutableTestIdentity.parse("ant:probe::example.ProbeTests#b"));
        assertEquals(expected, fragment.tests().keySet());
        for (var identity : expected) {
            String owner = "example.production." + identity.test().methodName().toUpperCase(Locale.ROOT);
            assertEquals(new TestCoverage(Set.of(owner), Set.of(new MethodIdentity(owner, "marker", "()I")),
                    TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE), fragment.tests().get(identity));
        }
        Path pairs = Files.createDirectory(run.directory().resolve("pairs"));
        Files.copy(fragmentPath, pairs.resolve("fragment-probe.json"));
        Files.write(pairs.resolve("tests-probe.json"), new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(
                1, fragment.revision(), fragment.shardId(), expected)));
        Path mapPath = run.directory().resolve("map.json.gz");
        Run join = command(List.of(java(), "-jar", System.getProperty("stp.test.cli.jar"), "join-fragments", "--dir", pairs.toString(),
                "--expected-shards", "1", "--output", mapPath.toString()), run.directory(), "join");
        assertEquals(0, join.exit(), join.output());
        var map = new ExecutableCoverageMapCodec().read(mapPath);
        assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState()); assertTrue(map.completeness().isComplete());
        assertEquals(fragment.tests(), map.tests()); assertTrue(map.unmapped().isEmpty());
        return fragment;
    }

    private Run fork(Path classes, String mode, boolean gson, boolean attach) throws Exception {
        Path directory = Files.createDirectory(temp.resolve(mode));
        Path sources = directory.resolve("sources.txt"); Files.writeString(sources, classes + "\n");
        List<String> command = new ArrayList<>(List.of(java(), "-Xlog:class+load=info:file=" + directory.resolve("classes.log")));
        if (attach) command.add("-javaagent:" + agent() + "=includes=example.production.;productionSourcesFile=" + sources
                + ";requireInstrumentation=true;revision=fixture;shardId=probe;executionTarget=ant:probe;output="
                + directory.resolve("diagnostic.json") + ";fragmentOutput=" + directory.resolve("fragment.json"));
        command.addAll(List.of("-cp", classes + (gson ? java.io.File.pathSeparator + legacy() : ""), "example.Application", mode));
        return command(command, directory, "application");
    }
    private static String origin(String output) { return output.lines().filter(line -> line.startsWith("GSON_ORIGIN=")).findFirst().orElseThrow(); }
    private Run command(List<String> command, Path directory, String label) throws Exception {
        Path log = directory.resolve(label + ".log");
        var process = new ProcessBuilder(command).directory(temp.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) { process.destroyForcibly(); fail("Timed out: " + command); }
        Files.writeString(directory.resolve(label + ".command.txt"), command + "\nexit=" + process.exitValue());
        return new Run(process.exitValue(), Files.readString(log), directory);
    }
    private record Run(int exit, String output, Path directory) { }

    private Path compile() throws Exception {
        Path src = Files.createDirectory(temp.resolve("src")), classes = Files.createDirectory(temp.resolve("classes"));
        Files.writeString(src.resolve("Application.java"), """
                package example;
                import com.sap.oss.smarttestpicker.runtime.RuntimeContextRegistry;
                import com.sap.oss.smarttestpicker.runtime.model.TestIdentity;
                import com.sap.oss.smarttestpicker.runtime.model.TestResult;
                public class Application {
                    public static void main(String[] args) throws Exception {
                        if (args[0].equals("standalone")) {
                            try { Class.forName("com.google.gson.Gson"); throw new AssertionError("Agent leaked application Gson"); }
                            catch (ClassNotFoundException expected) { System.out.println("APPLICATION_GSON_ABSENT"); }
                        } else {
                            Class<?> gson = Class.forName("com.google.gson.Gson"), parser = Class.forName("com.google.gson.JsonParser");
                            System.out.println("GSON_ORIGIN=" + gson.getProtectionDomain().getCodeSource().getLocation());
                            System.out.println("PARSER_ORIGIN=" + parser.getProtectionDomain().getCodeSource().getLocation());
                            System.out.println("PARSER_LOADER=" + parser.getClassLoader().getClass().getName());
                            Object instance = gson.getConstructor().newInstance();
                            String json = (String) gson.getMethod("toJson", Object.class).invoke(instance, java.util.Map.of("value", "expected"));
                            Object roundTrip = gson.getMethod("fromJson", String.class, Class.class).invoke(instance, json, java.util.Map.class);
                            if (!java.util.Map.of("value", "expected").equals(roundTrip)) throw new AssertionError(roundTrip);
                            System.out.println("JSON_ROUND_TRIP_OK");
                        }
                        if (args[0].equals("plain")) return;
                        var service = RuntimeContextRegistry.current().orElseThrow();
                        for (String method : new String[]{"a", "b"}) {
                            var identity = new TestIdentity("probe:" + method, method, "example.ProbeTests", method, "probe", "run-1", "pid-" + ProcessHandle.current().pid());
                            service.beginTest(identity);
                            int actual = method.equals("a") ? example.production.A.marker() : example.production.B.marker();
                            if (actual != (method.equals("a") ? 11 : 22)) throw new AssertionError(actual);
                            service.endTest(identity, TestResult.successful());
                            System.out.println("BODY_" + method);
                        }
                    }
                }
                """);
        Files.writeString(src.resolve("A.java"), "package example.production; public class A { public static int marker() { return 11; } }");
        Files.writeString(src.resolve("B.java"), "package example.production; public class B { public static int marker() { return 22; } }");
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "17", "-cp", agent().toString(), "-d", classes.toString(),
                src.resolve("Application.java").toString(), src.resolve("A.java").toString(), src.resolve("B.java").toString());
        assertEquals(0, result); return classes;
    }
}
