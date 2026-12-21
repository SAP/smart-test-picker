// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sap.oss.smarttestpicker.coverage.serialization.ExecutableCoverageFragmentCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import static com.sap.oss.smarttestpicker.maven.ReactorHeadTestInventoryMojoIntegrationTest.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeAggregationBoundaryIntegrationTest {
    @TempDir Path temporary;
    private static final String PLUGIN = "com.sap.oss.smart-test-picker:smart-test-picker-maven:"
            + System.getProperty("smartTestPicker.version") + ":";

    @Test void nativeReactorRetainsDeterministicAggregationAndRejectsUnsafeModuleInputs() throws Exception {
        Path root = copyFixture("schema-v3-reactor", temporary.resolve("reactor"));
        Path assignment = root.resolve("assignment.json");
        Files.writeString(assignment, """
                {"version":1,"revision":"reactor-revision","shardId":"reactor-shard","tests":[
                "maven:module-a::a.ATests#a1","maven:module-b::b.BTests#b2"]}
                """);
        Path fragment = root.resolve("target/aggregate.json"), evidence = root.resolve("target/evidence.json");
        String[] options = {"-DsmartTestPicker.testsFile=" + assignment,
                "-DsmartTestPicker.fragmentOutput=" + fragment, "-DsmartTestPicker.evidenceOutput=" + evidence};
        var commands = new java.util.ArrayList<>(List.of(PLUGIN + "prepare-reactor-executable-mapping", "verify",
                PLUGIN + "aggregate-reactor-coverage-fragment"));
        commands.addAll(List.of(options));
        var mapped = maven(root, commands.toArray(String[]::new));
        assertEquals(0, mapped.exitCode(), mapped.output());
        var decoded = new ExecutableCoverageFragmentCodec().deserialize(Files.readAllBytes(fragment));
        assertTrue(decoded.collectionCompleted());
        assertEquals(Set.of("maven:module-a::a.ATests#a1", "maven:module-b::b.BTests#b2"),
                decoded.tests().keySet().stream().map(Object::toString).collect(java.util.stream.Collectors.toSet()));
        byte[] accepted = Files.readAllBytes(fragment), acceptedEvidence = Files.readAllBytes(evidence);
        var rerun = aggregate(root, options);
        assertEquals(0, rerun.exitCode(), rerun.output());
        assertArrayEquals(accepted, Files.readAllBytes(fragment));
        assertArrayEquals(acceptedEvidence, Files.readAllBytes(evidence));
        Path input = root.resolve("module-b/target/stp/coverage-fragment-v3.json");
        Path proof = root.resolve("module-b/target/stp/execution-evidence-v2.json");
        String original = Files.readString(input), originalProof = Files.readString(proof);
        for (String fault : List.of("missing-fragment", "missing-evidence", "malformed", "revision", "shard",
                "incomplete", "foreign-owner", "unexpected", "evidence-revision", "evidence-shard",
                "evidence-target", "evidence-build-tool", "evidence-overlap", "evidence-foreign-owner")) {
            Files.writeString(input, original); Files.writeString(proof, originalProof);
            Files.write(fragment, accepted); Files.write(evidence, acceptedEvidence);
            JsonObject data = JsonParser.parseString(original).getAsJsonObject();
            JsonObject audit = JsonParser.parseString(originalProof).getAsJsonObject();
            switch (fault) {
                case "missing-fragment" -> Files.delete(input);
                case "missing-evidence" -> Files.delete(proof);
                case "malformed" -> Files.writeString(input, "{");
                case "revision" -> { data.addProperty("revision", "wrong"); Files.writeString(input, data.toString()); }
                case "shard" -> { data.addProperty("shardId", "wrong"); Files.writeString(input, data.toString()); }
                case "incomplete" -> { data.getAsJsonObject("collection").addProperty("completed", false); Files.writeString(input, data.toString()); }
                case "foreign-owner" -> Files.writeString(input, original.replace("maven:module-b::b.BTests#b2", "maven:module-a::a.ATests#a1"));
                case "unexpected" -> Files.writeString(input, original.replace("b.BTests#b2", "b.BTests#outside"));
                case "evidence-revision" -> { audit.addProperty("revision", "wrong"); Files.writeString(proof, audit.toString()); }
                case "evidence-shard" -> { audit.addProperty("shardId", "wrong"); Files.writeString(proof, audit.toString()); }
                case "evidence-target" -> { audit.addProperty("executionTarget", "maven:other"); Files.writeString(proof, audit.toString()); }
                case "evidence-build-tool" -> { audit.addProperty("executionTarget", "gradle::test"); Files.writeString(proof, audit.toString()); }
                case "evidence-overlap" -> { audit.getAsJsonArray("NON_EXECUTED").add("maven:module-b::b.BTests#b2"); Files.writeString(proof, audit.toString()); }
                case "evidence-foreign-owner" -> Files.writeString(proof, originalProof.replace("maven:module-b::b.BTests#b2", "maven:module-a::a.ATests#a1"));
                default -> throw new AssertionError(fault);
            }
            var rejected = aggregate(root, options);
            assertNotEquals(0, rejected.exitCode(), fault + "\n" + rejected.output());
            assertTrue(rejected.output().contains("aggregate-reactor-coverage-fragment"), rejected.output());
            assertFalse(Files.exists(fragment), fault); assertFalse(Files.exists(evidence), fault);
        }
    }

    private static Result aggregate(Path root, String[] options) throws Exception {
        var args = new java.util.ArrayList<>(List.of(PLUGIN + "aggregate-reactor-coverage-fragment"));
        args.addAll(List.of(options)); return maven(root, args.toArray(String[]::new));
    }
}
