package com.paperflow.adapters.files;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.WRITE;

final class ParseDirectoryCleaner {
    private static final Logger LOG = LoggerFactory.getLogger(ParseDirectoryCleaner.class);
    private static final Duration GRACE = Duration.ofHours(24);
    private final FileStorage files;

    ParseDirectoryCleaner(FileStorage files) {
        this.files = files;
    }

    void clean(Predicate<String> referenced) {
        Instant cutoff = Instant.now().minus(GRACE);
        try {
            for (String folder : List.of(ParseDirectories.STAGING, ParseDirectories.PARSED)) {
                scan(folder, cutoff, referenced);
            }
        } catch (IOException | RuntimeException error) {
            LOG.warn("Parse directory cleanup paused", error);
        }
    }

    private void scan(String folder, Instant cutoff, Predicate<String> referenced) throws IOException {
        Path root = files.storedPath(folder);
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return;
        try (var paths = Files.newDirectoryStream(root)) {
            for (Path path : paths) {
                if (Files.isDirectory(path, NOFOLLOW_LINKS) && isUuid(path.getFileName().toString())) {
                    remove(folder, path, cutoff, referenced);
                }
            }
        }
    }

    private void remove(String folder, Path path, Instant cutoff, Predicate<String> referenced) throws IOException {
        Path marker = path.resolve(ArtifactManifest.LOCK);
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)
                || !Files.getLastModifiedTime(marker, NOFOLLOW_LINKS).toInstant().isBefore(cutoff)) return;
        try (var channel = FileChannel.open(marker, WRITE, NOFOLLOW_LINKS); var lock = channel.tryLock()) {
            if (lock == null || referenced.test(folder + "/" + path.getFileName())) return;
            try (var paths = Files.walk(path)) {
                for (Path entry : paths.filter(entry -> !entry.equals(marker) && !entry.equals(path))
                        .sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(entry);
            }
            Files.delete(marker);
            Files.delete(path);
        } catch (OverlappingFileLockException | java.nio.file.NoSuchFileException ignored) {
            // A writer or another cleaner owns this directory.
        }
    }

    private static boolean isUuid(String value) {
        return value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }
}
