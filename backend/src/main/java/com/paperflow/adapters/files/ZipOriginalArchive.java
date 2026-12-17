package com.paperflow.adapters.files;

import com.paperflow.original.ImportRow;
import com.paperflow.original.OriginalArchive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

public final class ZipOriginalArchive implements OriginalArchive {
    private static final Logger LOG = LoggerFactory.getLogger(ZipOriginalArchive.class);
    private final FileStorage files;

    public ZipOriginalArchive(FileStorage files) {
        this.files = files;
    }

    @Override
    public List<Row> preflight(java.util.UUID id, InputStream content) throws IOException {
        String relative = location(id.toString());
        Path stored = files.newPath(relative);
        try {
            try (var output = Files.newOutputStream(stored)) {
                FileStorage.copy(content, output, FileStorage.MAX_ZIP_BYTES);
            }
            try (ZipFile zip = openZip(stored)) {
                return ZipManifest.read(zip, ZipManifest.validateEntries(zip));
            }
        } catch (ZipException error) {
            discard(id);
            String message = error.getMessage() != null && error.getMessage().contains("bad entry name")
                    ? "压缩包内文件名不是有效的 UTF-8 编码，请使用 UTF-8 编码重新压缩"
                    : "请上传有效的 ZIP 压缩包";
            throw new IllegalArgumentException(message, error);
        } catch (RuntimeException | IOException error) {
            discard(id);
            throw error;
        }
    }

    private static ZipFile openZip(Path stored) throws IOException {
        try {
            return new ZipFile(stored.toFile(), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("压缩包内文件名不是有效的 UTF-8 编码，请使用 UTF-8 编码重新压缩", error);
        }
    }

    @Override
    public Open open(String archive) throws IOException {
        if (archive == null) throw new IllegalArgumentException("任务缺少原件压缩包标识");
        UUID id = UUID.fromString(archive);
        if (!id.toString().equals(archive)) throw new IllegalArgumentException("原件压缩包标识无效");
        var zip = openZip(archivePath(id));
        try {
            ZipManifest.validateEntries(zip);
            return new OpenZip(zip);
        } catch (RuntimeException error) {
            zip.close();
            throw error;
        }
    }

    @Override
    public List<UUID> archives() throws IOException {
        Path root = files.storedPath("imports");
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return List.of();
        if (Files.isSymbolicLink(root)) throw new IOException("Ambiguous import archive directory: " + root);
        try (var children = Files.list(root)) {
            return children.filter(path -> Files.exists(path.resolve("batch.zip"), LinkOption.NOFOLLOW_LINKS))
                    .map(ZipOriginalArchive::archiveId).filter(Objects::nonNull).toList();
        }
    }

    @Override
    public void discard(UUID id) {
        try {
            Path path = archivePath(id);
            Files.delete(path);
            Files.delete(path.getParent());
        } catch (IOException error) {
            LOG.warn("Cannot remove original archive {}", id, error);
        }
    }

    private Path archivePath(UUID id) throws IOException {
        Path path = files.storedPath(location(id.toString()));
        if (Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent()) ||
                Files.isSymbolicLink(path.getParent().getParent())) {
            throw new IOException("Ambiguous original archive path: " + id);
        }
        return path;
    }

    private static UUID archiveId(Path directory) {
        String name = directory.getFileName().toString();
        try {
            UUID id = UUID.fromString(name);
            if (id.toString().equals(name)) return id;
        } catch (IllegalArgumentException ignored) {
            // Report unexpected paths without using them for cleanup.
        }
        LOG.warn("Ambiguous original archive directory {}", directory);
        return null;
    }

    private static String location(String id) {
        return "imports/" + UUID.fromString(id) + "/batch.zip";
    }

    private record OpenZip(ZipFile zip) implements Open {
        @Override
        public <T> T read(ImportRow row, Reader<T> reader) throws IOException {
            if (!ZipManifest.entryType(zip, row.entry()).equals(row.type())) {
                throw new IllegalArgumentException("包内原件格式已变化");
            }
            try (var content = zip.getInputStream(zip.getEntry(row.entry()))) {
                return reader.read(content);
            }
        }

        @Override
        public void close() throws IOException {
            zip.close();
        }
    }
}
