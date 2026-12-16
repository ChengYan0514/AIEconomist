package com.paperflow.adapters.files;

import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileStorageTest {
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8);

    @TempDir Path tempDir;

    @Test
    void readsHistoricalAndNewPathsFromSingleRootDirectory() throws IOException {
        Path legacyFile = tempDir.resolve("original/legacy.pdf");
        Files.createDirectories(legacyFile.getParent());
        Files.write(legacyFile, PDF);

        var storage = new FileStorage(tempDir);
        var legacyPaper = paper("legacy-001", true, "original/legacy.pdf", 0);
        assertThat(storage.originalAvailable(legacyPaper)).isTrue();
        assertThat(storage.original(legacyPaper)).isEqualTo(legacyFile.toRealPath());

        var stored = storage.save(new ByteArrayInputStream(PDF), "paper-002", "PDF");
        assertThat(stored.path()).startsWith("originals/").endsWith("/paper-002.pdf");
        var newPaper = paper("paper-002", false, stored.path(), 1);
        assertThat(storage.original(newPaper)).isEqualTo(tempDir.resolve(stored.path()).toRealPath());
        assertThat(storage.read(stored.path())).isEqualTo(tempDir.resolve(stored.path()).toRealPath());
    }

    @Test
    void checkReadWriteVerifiesAccessAndLeavesNoMarkerBehind() throws IOException {
        Path root = tempDir.resolve("dataset");
        var storage = new FileStorage(root);
        storage.checkReadWrite();
        assertThat(root).isEmptyDirectory();
    }

    @Test
    void rejectsPathTraversalOutsideStorageRoot() throws IOException {
        Path outside = tempDir.resolve("outside.pdf");
        Files.write(outside, PDF);
        Path root = tempDir.resolve("dataset");
        Files.createDirectories(root);

        var storage = new FileStorage(root);
        assertThatThrownBy(() -> storage.read("../outside.pdf")).isInstanceOf(NoSuchFileException.class);
        assertThatThrownBy(() -> storage.read("/etc/passwd")).isInstanceOf(NoSuchFileException.class);
    }

    private static Paper paper(String id, boolean legacy, String path, long revision) {
        return new Paper(id, legacy, "S123", "Test Journal", 2024, "Title", "Alice",
                null, null, null, "paper.pdf", path, "PDF", (long) PDF.length,
                revision, 1, false, null, null, null,
                PaperStatus.UNPROCESSED, CausalStatus.PREREQUISITE_MISSING, 0, null, null, null, null);
    }
}
