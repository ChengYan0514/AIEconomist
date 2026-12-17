package com.paperflow.adapters.files;

import com.paperflow.fulltext.ParseArtifact;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.zip.ZipInputStream;

final class MineruBundle {
    private static final long MAX_RESULT_BYTES = 1024L * 1024 * 1024;
    private final FileStorage files;

    MineruBundle(FileStorage files) {
        this.files = files;
    }

    void save(ParseArtifact staging, InputStream input) throws IOException {
        Path directory = files.storedPath(staging.storagePath());
        unpack(input, directory);
        if (!Files.isRegularFile(directory.resolve("structured_content.json"))) {
            throw new IOException("MinerU 4.1 结果缺少 structured_content.json");
        }
    }

    private void unpack(InputStream input, Path root) throws IOException {
        long remaining = MAX_RESULT_BYTES;
        int count = 0;
        var paths = new HashSet<Path>();
        try (var zip = new ZipInputStream(input)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                Path path = root.resolve(name).normalize();
                if (++count > 10000 || name.indexOf('\\') >= 0 || !path.startsWith(root) || path.equals(root)
                        || !paths.add(path) || path.getFileName().toString().startsWith(".paperflow-")
                        || Path.of(name).isAbsolute() || java.util.Arrays.asList(name.split("/")).contains("..")) {
                    throw new IOException("MinerU 产物的路径或条目数量无效");
                }
                if (entry.isDirectory()) {
                    if (zip.read() != -1) throw new IOException("MinerU 目录条目包含文件数据");
                    continue;
                }
                Files.createDirectories(path.getParent());
                try (var output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    remaining -= FileStorage.copy(zip, output, remaining);
                }
            }
        }
    }

}
