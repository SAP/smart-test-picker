// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.cli;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.model.*;
import com.sap.oss.smarttestpicker.coverage.serialization.*;
import com.sap.oss.smarttestpicker.selector.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class MultiTargetJoinFragmentsCommandTest {
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void publicationDoesNotRequireTheLogicalMapModel(boolean paired) throws Exception {
        var fixture = fixture("maven", false, "mapped");
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] {
                SmartTestPickerCli.class.getProtectionDomain().getCodeSource().getLocation(),
                ExecutableCoverageMap.class.getProtectionDomain().getCodeSource().getLocation()}, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("com.sap.oss.smarttestpicker.coverage.model.CoverageMap"))
                    throw new ClassNotFoundException("Retired logical map model is unavailable");
                if (!name.startsWith("com.sap.oss.smarttestpicker.")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> type = findLoadedClass(name);
                    if (type == null) type = findClass(name);
                    if (resolve) resolveClass(type);
                    return type;
                }
            }
        }) {
            var constructor = loader.loadClass(JoinFragmentsCommand.class.getName()).getDeclaredConstructor();
            constructor.setAccessible(true);
            var out = new StringWriter(); var err = new StringWriter();
            var args = new ArrayList<>(List.of("--output", root.resolve("map.gz").toString()));
            args.addAll(paired ? List.of("--dir", fixture.pairs.toString(), "--expected-shards", "2")
                    : List.of("--fragments-dir", fixture.fragments.toString(), "--assignments-dir", fixture.assignments.toString(),
                            "--head-inventory", root.resolve("head.json").toString()));
            int code = new CommandLine(constructor.newInstance()).setOut(new PrintWriter(out)).setErr(new PrintWriter(err))
                    .execute(args.toArray(String[]::new));
            assertEquals(0, code, err.toString());
            var map = new ExecutableCoverageMapCodec().read(root.resolve("map.gz"));
            assertEquals(Set.of(fixture.a, fixture.b), map.tests().keySet());
            assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState());
        }
    }
    @TempDir Path root;
    private static final CoverageMapRevision REV = new CoverageMapRevision("a".repeat(40));

    @ParameterizedTest
    @CsvSource({"maven,false,false", "maven,true,false", "gradle,false,false", "gradle,true,false",
            "maven,false,true", "maven,true,true", "gradle,false,true", "gradle,true,true"})
    void preservesOccurrencesEdgesAndScopeOwners(String tool, boolean paired, boolean oneShard) throws Exception {
        var fixture = fixture(tool, oneShard, "mapped");
        var result = run(fixture, paired);
        assertEquals(0, result.code, result.err);
        var map = new ExecutableCoverageMapCodec().read(root.resolve("map.gz"));
        assertEquals(CoverageMapLifecycleState.PUBLISHED, map.lifecycleState());
        assertEquals(REV, map.revision());
        assertTrue(map.completeness().isComplete());
        assertEquals(Set.of(fixture.a, fixture.b), map.tests().keySet());
        assertEquals(Set.of("example.ProductionA"), map.tests().get(fixture.a).coveredClasses());
        assertEquals(Set.of("example.ProductionB"), map.tests().get(fixture.b).coveredClasses());
        assertEquals(coverage("A").coveredMethods(), map.tests().get(fixture.a).coveredMethods());
        assertEquals(coverage("B").coveredMethods(), map.tests().get(fixture.b).coveredMethods());
        assertEquals(Set.of(fixture.a.target(), fixture.b.target()), map.setupScopes().stream().map(SetupScope::owner).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, map.setupScopes().size());
        for (var scope : map.setupScopes()) {
            assertEquals("same-scope", scope.id());
            assertEquals(Set.of(new TestContainer("example.ServiceTest")), scope.affectedContainers());
        }
        var summary = JsonParser.parseString(result.out).getAsJsonObject();
        assertFalse(summary.has("executionTarget"));
        assertEquals(List.of(fixture.a.target().toString(), fixture.b.target().toString()),
                summary.getAsJsonArray("executionTargets").asList().stream().map(e -> e.getAsString()).toList());
    }

    @ParameterizedTest
    @CsvSource({"false,FAILED", "true,FAILED", "false,SKIPPED", "true,SKIPPED"})
    void summaryIncludesTargetsWithOnlyNonMappedIdentities(boolean paired, String reason) throws Exception {
        var fixture = fixture("maven", false, reason);
        var result = run(fixture, paired);
        assertEquals(0, result.code, result.err);
        assertEquals(2, JsonParser.parseString(result.out).getAsJsonObject().getAsJsonArray("executionTargets").size());
        var map = new ExecutableCoverageMapCodec().read(root.resolve("map.gz"));
        assertEquals(Set.of(fixture.a), map.tests().keySet());
        assertTrue(map.completeness().isComplete());
        if (reason.equals("FAILED")) assertEquals(List.of(new ExecutableUnmappedTest(fixture.b, UnmappedReason.FAILED)), map.unmapped());
        else assertTrue(map.completeness().reportedTests().contains(fixture.b));
    }

    @ParameterizedTest
    @CsvSource({"false,mapped", "true,mapped", "false,FAILED", "true,FAILED", "false,SKIPPED", "true,SKIPPED", "false,scope", "true,scope"})
    void foreignOwnerValidInAnotherShardIsRejectedAndOutputPreserved(boolean paired, String fault) throws Exception {
        var fixture = fixture("maven", false, "mapped");
        var f = new ExecutableCoverageFragment(3, REV, new ShardId("0"),
                fault.equals("mapped") ? Map.of(fixture.a, coverage("A"), fixture.b, coverage("B")) : Map.of(fixture.a, coverage("A")),
                Set.of("FAILED", "SKIPPED").contains(fault) ? List.of(new ExecutableUnmappedTest(fixture.b, UnmappedReason.valueOf(fault))) : List.of(),
                fault.equals("scope") ? List.of(scope(fixture.b.target())) : List.of(), true);
        writeFragment(fixture, "0", f);
        var result = run(fixture, paired);
        assertNotEquals(0, result.code);
        assertTrue(result.err.contains("fragment-0.json"), result.err);
        assertTrue(result.err.contains(fault.equals("scope") ? fixture.b.target().toString() : fixture.b.toString()), result.err);
        assertFalse(Files.exists(root.resolve("map.gz")));
        Files.writeString(root.resolve("map.gz"), "previous map");
        assertNotEquals(0, run(fixture, paired).code);
        assertEquals("previous map", Files.readString(root.resolve("map.gz")));
    }

    private Fixture fixture(String tool, boolean oneShard, String second) throws Exception {
        Path pairs = Files.createDirectory(root.resolve("pairs"));
        Path fragments = Files.createDirectory(root.resolve("fragments"));
        Path assignments = Files.createDirectory(root.resolve("assignments"));
        var a = new ExecutableTestIdentity(ExecutionTarget.parse(tool.equals("maven") ? "maven:a" : "gradle::a:test"), new TestIdentity("example.ServiceTest", "works"));
        var b = new ExecutableTestIdentity(ExecutionTarget.parse(tool.equals("maven") ? "maven:b" : "gradle::b:test"), a.test());
        var fixture = new Fixture(pairs, fragments, assignments, a, b, oneShard ? 1 : 2);
        new ExecutableHeadTestInventoryCodec().write(root.resolve("head.json").toFile(), ExecutableHeadTestInventory.atRevision(REV.value(), Set.of(a, b)));
        for (int i = 0; i < fixture.count; i++) {
            var ids = oneShard ? Set.of(a,b) : Set.of(i == 0 ? a : b);
            byte[] assignment = new ExecutableShardAssignmentCodec().serialize(new ExecutableShardAssignment(1, REV, new ShardId(""+i), ids));
            Files.write(pairs.resolve("tests-"+i+".json"), assignment);
            Files.write(assignments.resolve("tests-"+i+".json"), assignment);
            Map<ExecutableTestIdentity, TestCoverage> mapped = new TreeMap<>();
            List<ExecutableUnmappedTest> unmapped = new ArrayList<>();
            List<SetupScope> scopes = new ArrayList<>();
            for (var id : ids) {
                if (id.equals(b) && !second.equals("mapped")) unmapped.add(new ExecutableUnmappedTest(id, UnmappedReason.valueOf(second)));
                else { mapped.put(id, coverage(id.equals(a) ? "A" : "B")); scopes.add(scope(id.target())); }
            }
            writeFragment(fixture, ""+i, new ExecutableCoverageFragment(3, REV, new ShardId(""+i), mapped, unmapped, scopes, true));
        }
        return fixture;
    }
    private void writeFragment(Fixture f, String shard, ExecutableCoverageFragment value) throws Exception {
        byte[] bytes = new ExecutableCoverageFragmentCodec().serialize(value);
        Files.write(f.pairs.resolve("fragment-"+shard+".json"), bytes);
        Files.write(f.fragments.resolve("fragment-"+shard+".json"), bytes);
    }
    private Result run(Fixture f, boolean paired) {
        var out = new StringWriter(); var err = new StringWriter();
        List<String> args = new ArrayList<>(List.of("join-fragments", "--output", root.resolve("map.gz").toString()));
        args.addAll(paired ? List.of("--dir", f.pairs.toString(), "--expected-shards", ""+f.count)
                : List.of("--fragments-dir", f.fragments.toString(), "--assignments-dir", f.assignments.toString(), "--head-inventory", root.resolve("head.json").toString()));
        int code = new CommandLine(new SmartTestPickerCli()).setOut(new PrintWriter(out)).setErr(new PrintWriter(err)).execute(args.toArray(String[]::new));
        return new Result(code, out.toString(), err.toString());
    }
    private static TestCoverage coverage(String suffix) {
        return new TestCoverage(Set.of("example.Production"+suffix), Set.of(new MethodIdentity("example.Production"+suffix,"value","()I")), TestOutcome.PASS, CollectionStatus.COLLECTED_WITH_COVERAGE);
    }
    private static SetupScope scope(ExecutionTarget owner) {
        return new SetupScope("same-scope", SetupScopeType.CONTAINER, Set.of("example.Setup"), Set.of(new TestContainer("example.ServiceTest")), owner);
    }
    private record Fixture(Path pairs, Path fragments, Path assignments, ExecutableTestIdentity a, ExecutableTestIdentity b, int count) {}
    private record Result(int code, String out, String err) {}
}
