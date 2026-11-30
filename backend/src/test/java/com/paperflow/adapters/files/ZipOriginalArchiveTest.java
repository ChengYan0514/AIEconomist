package com.paperflow.adapters.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipOriginalArchiveTest {
    @TempDir Path tempDir;

    @Test
    void rejectsNonUtf8ZipEntryNamesWithClearChineseMessageAndCleansUp() throws IOException {
        Path storage = tempDir.resolve("storage");
        var archive = new ZipOriginalArchive(new FileStorage(storage));
        byte[] gbkZip = buildZip(Charset.forName("GBK"),
                "manifest.csv", "source_id,year,paper_title,authors,file_path\nS123,2024,Title,Alice,论文/测试.pdf\n",
                "论文/测试.pdf", "%PDF-1.4\nbody");
        UUID jobId = UUID.randomUUID();

        assertThatThrownBy(() -> archive.preflight(jobId, new ByteArrayInputStream(gbkZip)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UTF-8")
                .hasMessageNotContaining("MALFORMED");
        assertThat(storage.resolve("imports").resolve(jobId.toString()).resolve("batch.zip")).doesNotExist();
    }

    @Test
    void rejectsCorruptedZipAndCleansUp() throws IOException {
        Path storage = tempDir.resolve("storage");
        var archive = new ZipOriginalArchive(new FileStorage(storage));
        UUID jobId = UUID.randomUUID();

        assertThatThrownBy(() -> archive.preflight(jobId, new ByteArrayInputStream("not a zip".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("请上传有效的 ZIP 压缩包");
        assertThat(storage.resolve("imports").resolve(jobId.toString()).resolve("batch.zip")).doesNotExist();
    }

    @Test
    void preflightsValidUtf8ZipWithChineseEntryNames() throws IOException {
        Path storage = tempDir.resolve("storage");
        var archive = new ZipOriginalArchive(new FileStorage(storage));
        byte[] utf8Zip = buildZip(StandardCharsets.UTF_8,
                "manifest.csv", "source_id,year,paper_title,authors,file_path\nS123,2024,Title,Alice,论文/测试.pdf\n",
                "论文/测试.pdf", "%PDF-1.4\nbody");

        var rows = archive.preflight(UUID.randomUUID(), new ByteArrayInputStream(utf8Zip));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).error()).isNull();
        assertThat(rows.get(0).type()).isEqualTo("PDF");
        assertThat(rows.get(0).file()).isEqualTo("论文/测试.pdf");
    }

    private static byte[] buildZip(Charset charset, String... pairs) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, charset)) {
            for (int i = 0; i < pairs.length; i += 2) {
                zip.putNextEntry(new ZipEntry(pairs[i]));
                zip.write(pairs[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
