// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

/** Copies tracked sources, or source-archive files without generated output. */
final class SourceTreeFixture {
    private SourceTreeFixture() { }

    static String version(Path root) throws IOException {
        var properties = new java.util.Properties();
        try (var input = Files.newInputStream(root.resolve("gradle.properties"))) {
            properties.load(input);
        }
        return properties.getProperty("stpVersion");
    }

    /** Changes active STP coordinates in a disposable fixture, leaving historical prose alone. */
    static void changeVersion(Path root, String version) throws IOException {
        Path properties = root.resolve("gradle.properties");
        Files.writeString(properties, Files.readString(properties).replaceFirst("(?m)^stpVersion=.*$",
                java.util.regex.Matcher.quoteReplacement("stpVersion=" + version)));
        var patterns = List.of(
                java.util.regex.Pattern.compile("(com\\.sap\\.oss\\.smart-test-picker:[\\w.-]+:(?:jar:)?)([0-9][\\w.-]+)"),
                java.util.regex.Pattern.compile("(id\\s+['\"]com\\.sap\\.oss\\.smart-test-picker['\"]\\s+version\\s+['\"])([0-9][\\w.-]+)"),
                java.util.regex.Pattern.compile("(?s)(<groupId>com\\.sap\\.oss\\.smart-test-picker</groupId>\\s*<artifactId>[^<]+</artifactId>\\s*<version>)([^<]+)"),
                java.util.regex.Pattern.compile("(smart-test-picker(?:-[a-z-]+)?-)([0-9]+\\.[0-9]+\\.[0-9]+(?:-SNAPSHOT)?)(?=(?:-all)?\\.(?:jar|zip))"),
                java.util.regex.Pattern.compile("(?m)(^STP_VERSION=)([0-9][\\w.-]+)"));
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = root.relativize(file);
                if (relative.startsWith("docs/history") || relative.startsWith("verification")
                        || relative.startsWith(".git") || relative.startsWith(".gradle")
                        || java.util.stream.StreamSupport.stream(relative.spliterator(), false)
                                .anyMatch(part -> part.toString().equals("build") || part.toString().equals("target"))) continue;
                String name = file.getFileName().toString();
                if (!(name.endsWith(".md") || name.endsWith(".gradle") || name.equals("pom.xml"))) continue;
                String before = Files.readString(file);
                String after = before;
                for (var pattern : patterns) {
                    after = pattern.matcher(after).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(match.group(1) + version));
                }
                if (!after.equals(before)) Files.writeString(file, after);
            }
        }
    }

    static void copy(Path source, Path destination) throws Exception {
        Process probe;
        try {
            probe = new ProcessBuilder("git", "rev-parse", "--show-toplevel")
                    .directory(source.toFile()).redirectErrorStream(true).start();
        } catch (IOException unavailableGit) {
            copyArchive(source, destination);
            return;
        }
        String top = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (probe.waitFor() == 0 && Path.of(top).toRealPath().equals(source.toRealPath())) {
            Process files = new ProcessBuilder("git", "ls-files", "-z")
                    .directory(source.toFile()).redirectErrorStream(true).start();
            String names = new String(files.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (files.waitFor() != 0) throw new IOException("Cannot list fixture sources: " + names);
            for (String name : names.split("\u0000")) {
                if (!name.isEmpty()) copyFile(source.resolve(name), destination.resolve(name));
            }
        } else {
            copyArchive(source, destination);
        }
    }

    private static void copyArchive(Path source, Path destination) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                Path relative = source.relativize(directory);
                if ((!directory.equals(source)
                        && List.of(".git", ".gradle", "build", "target").contains(directory.getFileName().toString()))
                        || relative.equals(Path.of("docs", "history"))
                        || relative.equals(Path.of("verification"))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                copyFile(file, destination.resolve(source.relativize(file)));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void copyFile(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination);
    }
}
