// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PreparedAsmMappingTest {
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void missingSessionFailsClearlyWithoutPreparingMapping(boolean emptyAssignment, @TempDir Path temp) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		var mojo = mojo(temp, "7.8-test", requests);
		if (emptyAssignment) Files.writeString(temp.resolve("assignment.json"), """
			{"version":1,"revision":"rev","shardId":"shard","tests":[]}
			""");
		set(mojo, "session", null);
		Path aggregate = temp.resolve("accepted-fragment.json");
		Path evidence = temp.resolve("accepted-evidence.json");
		Files.writeString(aggregate, "previous fragment");
		Files.writeString(evidence, "previous evidence");
		set(mojo, "aggregateOutput", aggregate.toFile());
		set(mojo, "aggregateEvidenceOutput", evidence.toFile());

		var failure = assertThrows(MojoExecutionException.class, mojo::execute);
		assertAll(
				() -> assertTrue(failure.getMessage().contains("Maven session is required for executable mapping preparation"), failure.getMessage()),
				() -> assertEquals(0, requests.get()),
				() -> assertFalse(Files.exists(temp.resolve("target"))),
				() -> assertFalse(Files.exists(aggregate)),
				() -> assertFalse(Files.exists(evidence)));
	}

	@Test void frozenCollectorRejectsCliOverridesBeforeResolution(@TempDir Path temp) throws Exception {
		for (String expected : List.of("ASM", "JACOCO")) {
			AtomicInteger requests = new AtomicInteger();
			var mojo = mojo(temp, "7.8-test", requests);
			set(mojo, "expectedCollector", expected);
			var field = PrepareReactorExecutableMappingMojo.class.getDeclaredField("session"); field.setAccessible(true);
			String effective = expected.equals("ASM") ? "JACOCO" : "ASM";
			((MavenSession) field.get(mojo)).getUserProperties().setProperty("smartTestPicker.coverageCollector", effective);
			var failure = assertThrows(MojoExecutionException.class, mojo::execute);
			assertTrue(failure.getMessage().contains("Mapping collector mismatch: manifest=" + expected + ", effective=" + effective), failure.getMessage());
			assertEquals(0, requests.get());
			assertFalse(Files.exists(temp.resolve("target")));
		}
	}
	@Test void missingAgentFailsClosedAtAlignedPluginVersion(@TempDir Path temp) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		var mojo = mojo(temp, "7.8-test", requests);
		var failure = assertThrows(MojoExecutionException.class, mojo::execute);
		assertTrue(failure.getMessage().contains("Cannot resolve ASM mapping agent com.sap.oss.smart-test-picker:stp-agent:jar:7.8-test"), failure.getMessage());
		assertEquals(1, requests.get());
		assertFalse(Files.exists(temp.resolve("target")), "Resolution failure must precede configuration/attachment");
	}
	@Test void unknownPluginVersionHasNoFallback(@TempDir Path temp) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		var mojo = mojo(temp, null, requests);
		var failure = assertThrows(MojoExecutionException.class, mojo::execute);
		assertTrue(failure.getMessage().contains("Cannot determine the running Maven plugin version"));
		assertEquals(0, requests.get());
	}
	@Test void guardPrecedesResolutionEvenWithUnavailableAgent(@TempDir Path temp) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		var mojo = mojo(temp, "7.8-test", requests);
		var field = PrepareReactorExecutableMappingMojo.class.getDeclaredField("session"); field.setAccessible(true);
		((MavenSession) field.get(mojo)).getUserProperties().setProperty("forkCount", "2");
		var failure = assertThrows(MojoExecutionException.class, mojo::execute);
		assertTrue(failure.getMessage().contains("unsupported forkCount=2"));
		assertEquals(0, requests.get());
	}
	@Test void scopeValidationNormalizesPrefixesAndRejectsEmptyEntries() {
		assertEquals("a.,b.", AsmMappingAttachment.prefixes(" b/ , a., b.", true));
		assertEquals("", AsmMappingAttachment.prefixes(null, false));
		assertThrows(IllegalArgumentException.class, () -> AsmMappingAttachment.prefixes("a.,", true));
		assertThrows(IllegalArgumentException.class, () -> AsmMappingAttachment.prefixes("*", true));
	}

	private static PrepareReactorExecutableMappingMojo mojo(Path temp, String version, AtomicInteger requests) throws Exception {
		var project = new MavenProject(); project.setFile(temp.resolve("pom.xml").toFile());
		project.setArtifactId("fixture"); project.setExecutionRoot(true);
		var build = new Build(); build.setDirectory(temp.resolve("target").toString());
		build.setOutputDirectory(temp.resolve("target/classes").toString()); project.setBuild(build);
		var request = new DefaultMavenExecutionRequest();
		request.getUserProperties().setProperty("smartTestPicker.coverageCollector", "ASM");
		var session = new MavenSession(null, new DefaultRepositorySystemSession(), request, new DefaultMavenExecutionResult());
		session.setCurrentProject(project);
		var descriptor = new PluginDescriptor(); descriptor.setVersion(version);
		Path assignment = temp.resolve("assignment.json");
		Files.writeString(assignment, """
			{"version":1,"revision":"rev","shardId":"shard","tests":["maven:.::fixture.Test#test"]}
			""");
		var mojo = new PrepareReactorExecutableMappingMojo();
		set(mojo, "runtimeInformation", new org.apache.maven.rtinfo.RuntimeInformation() {
			@Override public String getMavenVersion() { return "3.9.15"; }
			@Override public boolean isMavenVersion(String range) { throw new UnsupportedOperationException("Not used by this fixture"); }
		});
		set(mojo, "project", project); set(mojo, "session", session); set(mojo, "reactorProjects", List.of(project));
		set(mojo, "pluginDescriptor", descriptor); set(mojo, "assignmentFile", assignment.toFile());
		set(mojo, "revision", "rev"); set(mojo, "shardId", "shard"); set(mojo, "asmIncludes", "fixture.");
		set(mojo, "repositorySystem", Proxy.newProxyInstance(RepositorySystem.class.getClassLoader(), new Class<?>[]{RepositorySystem.class},
				(proxy, method, args) -> {
					assertEquals("resolveArtifact", method.getName()); requests.incrementAndGet();
					var artifact = ((ArtifactRequest) args[1]).getArtifact();
					assertEquals("7.8-test", artifact.getVersion()); assertEquals("", artifact.getClassifier());
					throw new ArtifactResolutionException(List.of(), "fixture agent unavailable");
				}));
		return mojo;
	}
	private static void set(Object target, String name, Object value) throws Exception {
		var field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
	}
}
