// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import com.sap.oss.smarttestpicker.selector.ExecutableHeadTestInventoryCodec;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HeadInventoryFunctionalTest {
	@TempDir Path project;
	@Test void generatesExactInventoryWithoutExecutingTests() throws Exception {
		Files.writeString(project.resolve("settings.gradle"), "rootProject.name='inventory-fixture'\n");
		Files.writeString(project.resolve(".gitignore"), "build/\n.gradle/\n");
		Files.writeString(project.resolve("build.gradle"), """
			plugins { id 'java'; id 'com.sap.oss.smart-test-picker' }
			repositories { mavenCentral() }
			dependencies {
			  testImplementation 'org.junit.jupiter:junit-jupiter:5.9.3'
			  testImplementation 'org.junit.jupiter:junit-jupiter-params:5.9.3'
			  testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.9.3'
			}
			test { useJUnitPlatform() }
			smartTestPicker { revision = providers.systemProperty('fixture.revision') }
			""");
		Path source = Files.createDirectories(project.resolve("src/test/java/example"));
		Files.writeString(source.resolve("InventoryTests.java"), """
			package example;
			import org.junit.jupiter.api.*;
			import org.junit.jupiter.params.ParameterizedTest;
			import org.junit.jupiter.params.provider.ValueSource;
			public class InventoryTests {
			  @Test void ordinary() { throw new AssertionError("executed"); }
			  @Disabled @Test void disabled() { throw new AssertionError("executed"); }
			  @Test void overloaded(String value) { throw new AssertionError("executed"); }
			  @Test void overloaded(int value) { throw new AssertionError("executed"); }
			  @ParameterizedTest @ValueSource(strings={"a","b"}) void parameterized(String value) { throw new AssertionError("executed"); }
			  @Nested class NestedGroup { @Test void nested() { throw new AssertionError("executed"); } }
			}
			""");
		git("init", "-q");
		git("config", "user.name", "Fixture");
		git("config", "user.email", "fixture@example.invalid");
		git("config", "commit.gpgsign", "false");
		git("config", "tag.gpgsign", "false");
		git("add", ".");
		git("commit", "-qm", "Inventory fixture");
		String revision = git("rev-parse", "HEAD");
		var result = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
				.withArguments("generateGradleExecutableHeadTestInventory", "-Dfixture.revision=" + revision,
						"--info", "--stacktrace").forwardOutput().build();
		assertEquals(SUCCESS, result.task(":generateGradleExecutableHeadTestInventory").getOutcome());
		assertNull(result.task(":test"));
		assertFalse(Files.exists(project.resolve("executed")));
		var inventory = new ExecutableHeadTestInventoryCodec().read(
				project.resolve("build/executable-head-test-inventory.json").toFile());
		assertEquals(revision, inventory.revision());
		assertEquals(List.of("gradle::test::example.InventoryTests#disabled", "gradle::test::example.InventoryTests#ordinary",
				"gradle::test::example.InventoryTests#overloaded(int)", "gradle::test::example.InventoryTests#overloaded(java.lang.String)",
				"gradle::test::example.InventoryTests#parameterized(java.lang.String)", "gradle::test::example.InventoryTests$NestedGroup#nested"),
				inventory.runnableTests().stream().map(Object::toString).sorted().toList());
	}

	private String git(String... arguments) throws Exception {
		var command = new ArrayList<>(List.of("git"));
		command.addAll(List.of(arguments));
		var process = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		assertEquals(0, process.waitFor(), output);
		return output.trim();
	}
}
