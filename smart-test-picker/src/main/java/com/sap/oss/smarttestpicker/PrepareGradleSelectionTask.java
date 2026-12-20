// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.io.IOException;
import java.nio.file.Files;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Invalidates the previous decision before discovery can fail in a new selection invocation. */
@DisableCachingByDefault(because = "Every selection attempt must invalidate previous executable decisions")
public abstract class PrepareGradleSelectionTask extends DefaultTask {
    @Input @Optional public abstract Property<String> getIntegrationRevision();
    @Input @Optional public abstract Property<String> getPrBaseRevision();
    @Input @Optional public abstract Property<String> getPrHeadRevision();
    @Internal public abstract RegularFileProperty getSelectedTestsFile();
    @Internal public abstract RegularFileProperty getResultFile();

    @TaskAction public void prepare() {
        try {
            Files.deleteIfExists(getSelectedTestsFile().get().getAsFile().toPath());
            Files.deleteIfExists(getResultFile().get().getAsFile().toPath());
        } catch (IOException failure) {
            throw new GradleException("Cannot invalidate previous test selection", failure);
        }
        if (getIntegrationRevision().getOrElse("").isBlank() || getPrBaseRevision().getOrElse("").isBlank()
                || getPrHeadRevision().getOrElse("").isBlank()) {
            throw new GradleException("Selection requires integrationRevision, prBaseRevision, and prHeadRevision");
        }
    }
}
