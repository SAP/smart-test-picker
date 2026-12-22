// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.nio.file.Files;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Resolves the collector in its owning project and exports an ordered Java manifest classpath. */
@DisableCachingByDefault(because = "The manifest refers to the current local dependency locations")
public abstract class ResolveStpJacocoRuntimeTask extends DefaultTask {
    public ResolveStpJacocoRuntimeTask() { GradleMappingExecution.fresh(this); }
    @Classpath public abstract ConfigurableFileCollection getRuntimeClasspath();
    @OutputFile public abstract RegularFileProperty getOutputFile();

    @TaskAction public void resolve() throws java.io.IOException {
        // A task output crosses project boundaries without carrying a foreign Configuration.
        // Manifest URLs retain the original order, JAR locations and directory classpath entries.
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, getRuntimeClasspath().getFiles().stream()
                .map(file -> file.toURI().toASCIIString()).collect(Collectors.joining(" ")));
        var output = getOutputFile().get().getAsFile().toPath();
        Files.createDirectories(output.getParent());
        try (var jar = new JarOutputStream(Files.newOutputStream(output), manifest)) { }
    }
}
