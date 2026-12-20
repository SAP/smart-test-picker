// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sap.oss.smarttestpicker.selector.SelectionOutput;

import static org.junit.jupiter.api.Assertions.*;


class SmartTestFilterTest
{

	@TempDir
	Path tempDir;

	@Test void executableDecisionCannotBeAppliedAsALogicalFilter() {
		SelectionOutput output = new SelectionOutput("SELECTED", "selected", List.of("example.Test#works"), Map.of());
		output.setSelectedExecutableTests(List.of("maven:module-a::example.Test#works"));
		var failure = assertThrows(IllegalArgumentException.class,
				() -> SmartTestFilter.writeIncludesFile(output, tempDir.resolve("includes").toFile(), false));
		assertTrue(failure.getMessage().contains("target-specific"));
	}

	@Test
	void fullSuiteRemovesStaleRestrictiveFile() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();
		Files.createDirectories(includesFile.toPath().getParent());
		Files.writeString(includesFile.toPath(), "stale.Restriction");
		SelectionOutput output = new SelectionOutput();
		output.setStatus("FULL_SUITE");

		SmartTestFilter.writeIncludesFile(output, includesFile, false);

		assertFalse(includesFile.exists());
	}

	@Test
	void nullAndUnknownOutputFailOpenByRemovingRestriction() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();

		SmartTestFilter.writeIncludesFile(null, includesFile, false);
		assertFalse(includesFile.exists());
		Files.createDirectories(includesFile.toPath().getParent());
		Files.writeString(includesFile.toPath(), "stale");
		SelectionOutput unknown = new SelectionOutput(); unknown.setStatus("FUTURE");
		SmartTestFilter.writeIncludesFile(unknown, includesFile, false);
		assertFalse(includesFile.exists());
	}

	@Test
	void writesSentinelForNoneWithoutUnmapped() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();
		SelectionOutput output = new SelectionOutput();
		output.setStatus("NONE");

		SmartTestFilter.writeIncludesFile(output, includesFile, false);

		List<String> lines = Files.readAllLines(includesFile.toPath());
		assertEquals(1, lines.size());
		assertEquals("__no_tests_to_run__", lines.get(0));
	}

	@Test
	void noneIgnoresDiagnosticUnmappedAndWritesSentinel() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();
		SelectionOutput output = new SelectionOutput();
		output.setStatus("NONE");

		Map<String, String> unmapped = new LinkedHashMap<>();
		unmapped.put("com.example.NewTest", "Not in coverage map");
		output.setUnmappedTests(unmapped);

		SmartTestFilter.writeIncludesFile(output, includesFile, false);

		List<String> lines = Files.readAllLines(includesFile.toPath());
		assertEquals(List.of("__no_tests_to_run__"), lines);
	}

	@Test
	void writesSelectedClassPatterns() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();
		SelectionOutput output = new SelectionOutput();
		output.setStatus("SELECTED");
		output.setSelectedTests(List.of(
				"com.example.FooTest#testA",
				"com.example.FooTest#testB",
				"com.example.BarTest#testC"));

		SmartTestFilter.writeIncludesFile(output, includesFile, false);

		List<String> lines = Files.readAllLines(includesFile.toPath());
		assertTrue(lines.contains("com.example.FooTest"));
		assertTrue(lines.contains("com.example.BarTest"));
		assertEquals(2, lines.size(), "Duplicate classes should be deduplicated");
	}

	@Test
	void selectedUsesOnlyMandatorySelectedTests() throws IOException
	{
		File includesFile = tempDir.resolve("target/includes.txt").toFile();
		SelectionOutput output = new SelectionOutput();
		output.setStatus("SELECTED");
		output.setSelectedTests(List.of("com.example.FooTest#testA"));

		Map<String, String> unmapped = new LinkedHashMap<>();
		unmapped.put("com.example.NewTest", "Not in coverage map");
		output.setUnmappedTests(unmapped);

		SmartTestFilter.writeIncludesFile(output, includesFile, false);

		List<String> lines = Files.readAllLines(includesFile.toPath());
		assertTrue(lines.contains("com.example.FooTest"));
		assertEquals(List.of("com.example.FooTest"), lines);
	}
}
