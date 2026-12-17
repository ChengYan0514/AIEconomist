package com.paperflow.adapters.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

class ParseDirectoryCleanerTest {
    @TempDir Path root;

    @Test void waitsForGraceDbConfirmationAndWriterAndPreservesUnmarkedHistory() throws Exception {
        var cleaner = new ParseDirectoryCleaner(new FileStorage(root));
        Path staging = marked("parse-staging", true);
        Path published = marked("parsed", true);
        Path recent = marked("parsed", false);
        Path legacy = Files.createDirectories(root.resolve("parsed").resolve(UUID.randomUUID().toString()));
        Path orphan = marked("parsed", true);
        try (var writer = FileChannel.open(staging.resolve(ArtifactManifest.LOCK), WRITE); var lock = writer.lock()) {
            cleaner.clean(path -> { throw new IllegalStateException("database unavailable"); });
            assertThat(orphan).exists();
            cleaner.clean(path -> path.endsWith(published.getFileName().toString()));
            assertThat(recent).exists();
            assertThat(staging).exists();
            assertThat(published).exists();
            assertThat(legacy).exists();
            assertThat(orphan).doesNotExist();
        }
        cleaner.clean(path -> path.endsWith(published.getFileName().toString()));
        assertThat(staging).doesNotExist();
    }

    private Path marked(String folder, boolean expired) throws Exception {
        Path path = Files.createDirectories(root.resolve(folder).resolve(UUID.randomUUID().toString()));
        Path marker = Files.createFile(path.resolve(ArtifactManifest.LOCK));
        if (expired) Files.setLastModifiedTime(marker, FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS)));
        Files.writeString(path.resolve("content.json"), "[]");
        return path;
    }
}
