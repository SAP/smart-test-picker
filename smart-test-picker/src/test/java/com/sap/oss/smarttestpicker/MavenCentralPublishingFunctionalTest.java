// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MavenCentralPublishingFunctionalTest {
    @TempDir Path temporary;

    @Test
    void uploadPlansExistingPublicationsWithoutAutomaticRelease() throws Exception {
        String output = runner("publishToMavenCentral", "-PcentralUpload=true",
                "-PstpVersion=0.0.0-publishing-test", "--dry-run").build().getOutput();
        for (String task : new String[] {
                ":smart-test-picker:publishPluginMavenPublicationToMavenCentralRepository",
                ":smart-test-picker:publishSmartTestPickerPluginMarkerMavenPublicationToMavenCentralRepository",
                ":smart-test-picker-common:publishMavenJavaPublicationToMavenCentralRepository",
                ":smart-test-picker-core:publishMavenJavaPublicationToMavenCentralRepository",
                ":smart-test-picker-maven:publishMavenPluginPublicationToMavenCentralRepository",
                ":stp-agent:publishAgentPublicationToMavenCentralRepository",
                ":smart-test-picker-cli:publishCliPublicationToMavenCentralRepository"}) {
            assertTrue(output.contains(task + " SKIPPED"), output);
        }
        assertFalse(output.contains("enableAutomaticMavenCentralPublishing"), output);
        assertFalse(output.contains(":stp-runtime:publish"), output);
        assertFalse(output.contains(":stp-junit-adapter:publish"), output);
        assertEquals(7, output.lines().filter(line -> line.endsWith("ToMavenCentralRepository SKIPPED")
                && !line.contains("publishAllPublications")).count(), output);
    }

    @Test
    void ordinaryLocalPublicationDoesNotEnableCentralUpload() throws Exception {
        String output = runner("stageReadinessArtifacts", "--dry-run").build().getOutput();
        assertTrue(output.contains("ToReadinessRepository"), output);
        assertFalse(output.contains("ToMavenCentralRepository"), output);
        assertFalse(output.contains("prepareMavenCentralPublishing"), output);
    }

    @Test
    void snapshotUploadFailsBeforePreparingAnyDeployment() throws Exception {
        String output = runner("publishToMavenCentral", "-PcentralUpload=true",
                "-PstpVersion=0.0.0-SNAPSHOT").buildAndFail().getOutput();
        assertTrue(output.contains("requires a non-SNAPSHOT stpVersion"), output);
        assertFalse(output.contains("> Task :smart-test-picker:prepareMavenCentralPublishing"), output);
    }

    @Test
    void unsignedReleaseFailsBeforePreparingAnyDeployment() throws Exception {
        String output = runner("publishToMavenCentral", "-PcentralUpload=true",
                "-PstpVersion=0.0.0-publishing-test").buildAndFail().getOutput();
        assertTrue(output.contains("requires STP_SIGNING_KEY"), output);
        assertFalse(output.contains("> Task :smart-test-picker:prepareMavenCentralPublishing"), output);
    }

    private GradleRunner runner(String... arguments) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("project"));
        SourceTreeFixture.copy(Path.of(System.getProperty("stp.test.source.root")), root);
        var environment = new HashMap<>(System.getenv());
        environment.remove("STP_SIGNING_KEY");
        environment.remove("STP_SIGNING_PASSWORD");
        environment.remove("ORG_GRADLE_PROJECT_mavenCentralUsername");
        environment.remove("ORG_GRADLE_PROJECT_mavenCentralPassword");
        environment.remove("CENTRAL_TOKEN_USERNAME");
        environment.remove("CENTRAL_TOKEN_PASSWORD");
        var options = new java.util.ArrayList<>(java.util.List.of(arguments));
        options.addAll(java.util.List.of("--max-workers=2", "--console=plain"));
        return GradleRunner.create().withProjectDir(root.toFile()).withEnvironment(environment)
                .withArguments(options);
    }
}
