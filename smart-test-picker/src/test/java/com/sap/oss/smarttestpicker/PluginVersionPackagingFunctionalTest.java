// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarFile;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE;
import static org.junit.jupiter.api.Assertions.*;

class PluginVersionPackagingFunctionalTest {
    @TempDir Path temporary;

    @Test
    void successiveVersionsUpdatePackagedResourceAndPublicationWithoutCleaning() throws Exception {
        Path root = Files.createDirectories(temporary.resolve("project"));
        SourceTreeFixture.copy(Path.of(System.getProperty("stp.test.source.root")), root);
        Properties properties = new Properties();
        try (var input = Files.newInputStream(root.resolve("gradle.properties"))) {
            properties.load(input);
        }
        String release = properties.getProperty("stpVersion").replaceFirst("-SNAPSHOT$", "");
        String[] parts = release.split("\\.");
        String next = parts[0] + "." + parts[1] + "." + (Integer.parseInt(parts[2]) + 1) + "-SNAPSHOT";
        for (String version : List.of(release + "-SNAPSHOT", release, next)) {
            BuildResult result = publish(root, version);
            assertEquals(SUCCESS, result.task(":smart-test-picker:writePluginVersion").getOutcome(),
                    "Changing the version must regenerate the embedded resource without clean or rerun-tasks");
            Path repository = root.resolve("build/functional-test-maven-repository");
            Path jar = root.resolve("smart-test-picker/build/libs/smart-test-picker-" + version + ".jar");
            try (JarFile archive = new JarFile(jar.toFile())) {
                assertEquals(version, archive.getManifest().getMainAttributes().getValue("Implementation-Version"));
                try (var resource = archive.getInputStream(archive.getJarEntry("META-INF/smart-test-picker/plugin-version.txt"))) {
                    assertEquals(version, new String(resource.readAllBytes(), StandardCharsets.UTF_8).trim());
                }
            }
            Path publication = root.resolve("smart-test-picker/build/publications/pluginMaven");
            var pom = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(publication.resolve("pom-default.xml").toFile());
            var versions = pom.getElementsByTagName("version");
            assertEquals(version, versions.item(0).getTextContent());
            var metadata = JsonParser.parseString(Files.readString(publication.resolve("module.json"))).getAsJsonObject();
            assertEquals(version, metadata.getAsJsonObject("component").get("version").getAsString());
            var marker = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(root.resolve(
                    "smart-test-picker/build/publications/smartTestPickerPluginMarkerMaven/pom-default.xml").toFile());
            var markerVersions = marker.getElementsByTagName("version");
            assertEquals(2, markerVersions.getLength());
            for (int i = 0; i < markerVersions.getLength(); i++) {
                assertEquals(version, markerVersions.item(i).getTextContent());
            }
            try (var files = Files.walk(repository.resolve("com/sap/oss/smart-test-picker/smart-test-picker/" + version))) {
                Path published = files.filter(path -> path.getFileName().toString().endsWith(".jar"))
                        .filter(path -> !path.getFileName().toString().contains("-sources"))
                        .filter(path -> !path.getFileName().toString().contains("-javadoc")).findFirst().orElseThrow();
                assertEquals(-1L, Files.mismatch(jar, published), "The published plugin must be the inspected JAR");
            }
            System.out.println("PACKAGED " + version + ": resource, manifest, POM, module metadata and marker agree; "
                    + "writePluginVersion=" + result.task(":smart-test-picker:writePluginVersion").getOutcome());
        }
        assertEquals(UP_TO_DATE, publish(root, next).task(":smart-test-picker:writePluginVersion").getOutcome(),
                "An unchanged version must retain normal incremental behavior");
        System.out.println("REPEATED " + next + ": writePluginVersion=UP_TO_DATE");
    }

    private BuildResult publish(Path root, String version) {
        return GradleRunner.create().withProjectDir(root.toFile()).withArguments(
                ":smart-test-picker:publishAllPublicationsToFunctionalTestRepository", "-PstpVersion=" + version,
                "--max-workers=2", "--console=plain", "--stacktrace").build();
    }
}
