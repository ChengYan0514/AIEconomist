package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ContentBlock;
import com.paperflow.fulltext.ParseArtifact;
import com.paperflow.fulltext.ParseArtifact.CacheKey;
import com.paperflow.fulltext.ParseStorage;
import com.paperflow.fulltext.Sha256;
import com.paperflow.paper.model.Paper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import static com.paperflow.adapters.files.ArtifactManifest.LOCK;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

public final class ParseDirectories implements ParseStorage {
    static final String STAGING = "parse-staging";
    static final String PARSED = "parsed";
    private static final String CONTENT = "structured_content.json";
    private final FileStorage files;
    private final ArtifactManifest manifest;

    public ParseDirectories(FileStorage files, ObjectMapper json) {
        this.files = files;
        this.manifest = new ArtifactManifest(json);
    }

    @Override public boolean canStage() {
        try {
            checkCapacity();
            return true;
        } catch (IOException error) {
            return false;
        }
    }

    @Override public void checkCapacity() throws IOException {
        if (Files.getFileStore(files.newPath(STAGING + "/capacity").getParent()).getUsableSpace() < 2L * 1024 * 1024 * 1024) {
            throw new IOException("磁盘可用空间不足，暂缓解析");
        }
    }

    @Override public String originalSha256(Paper paper) throws IOException {
        return Sha256.read(Files.newInputStream(files.original(paper)));
    }

    @Override public void verifyOriginal(Paper paper) throws IOException {
        try (var input = Files.newInputStream(files.original(paper))) {
            FileStorage.validateHeader(input.readNBytes(1024), "PDF");
        }
    }

    @Override public void validateAssets(ParseArtifact artifact, List<ContentBlock> blocks) throws IOException {
        if (blocks.size() > 50000 || blocks.stream().noneMatch(ParseDirectories::usable)) {
            throw new IOException("解析产物缺少可用内容块");
        }
        Path root = files.storedPath(artifact.storagePath()).toRealPath();
        for (var block : blocks) {
            if (block.imagePath() == null) continue;
            Path asset = files.read(artifact.storagePath() + "/" + block.imagePath());
            if (!asset.startsWith(root)) throw new IOException("图片路径超出解析产物目录");
        }
    }

    private static boolean usable(ContentBlock block) {
        return !"discarded".equals(block.type()) && (block.imagePath() != null || (block.text() != null && !block.text().isBlank()));
    }

    @Override public boolean sameBlocks(List<ContentBlock> left, List<ContentBlock> right) throws IOException {
        return left.size() == right.size() && manifest.blockDigest(left).equals(manifest.blockDigest(right));
    }

    @Override public void verify(ParseArtifact source, List<ContentBlock> blocks) throws IOException {
        files.read(source.contentPath());
        if (source.manifestSha256() == null || source.legacy() || !source.storagePath().equals(PARSED + "/" + source.parseId())
                || !source.contentPath().equals(source.storagePath() + "/" + CONTENT)
                || (source.markdownPath() != null && !source.markdownPath().equals(source.storagePath() + "/markdown.md"))
                || !manifest.verify(files.storedPath(source.storagePath()), blocks, source.manifestSha256())) {
            throw new IOException("解析缓存清单校验失败");
        }
        validateAssets(source, blocks);
    }

    @Override public Draft stage(Paper paper, CacheKey key) throws IOException {
        checkCapacity();
        UUID id = UUID.randomUUID();
        String folder = STAGING + "/" + id;
        Path path = Files.createDirectory(files.newPath(STAGING + "/prepare").resolveSibling(id.toString()));
        var channel = FileChannel.open(path.resolve(LOCK), CREATE_NEW, WRITE);
        try {
            return new DirectoryDraft(paper, key, id, folder, path, channel, channel.lock());
        } catch (IOException | RuntimeException error) {
            channel.close();
            throw error;
        }
    }

    @Override public void clean(Predicate<String> referenced) {
        new ParseDirectoryCleaner(files).clean(referenced);
    }

    private final class DirectoryDraft implements Draft {
        private final Paper paper;
        private final CacheKey key;
        private final UUID id;
        private final String folder;
        private final Path path;
        private final FileChannel channel;
        private final FileLock lock;

        DirectoryDraft(Paper paper, CacheKey key, UUID id, String folder, Path path, FileChannel channel, FileLock lock) {
            this.paper = paper;
            this.key = key;
            this.id = id;
            this.folder = folder;
            this.path = path;
            this.channel = channel;
            this.lock = lock;
        }

        @Override public ParseArtifact artifact() {
            return metadata(folder, null);
        }

        @Override public ParseArtifact seal(List<ContentBlock> blocks) throws IOException {
            validateAssets(artifact(), blocks);
            String digest = manifest.write(path, blocks);
            return move(digest);
        }

        @Override public ParseArtifact copy(ParseArtifact source, List<ContentBlock> blocks) throws IOException {
            Path from = files.storedPath(source.storagePath());
            try (var entries = Files.walk(from)) {
                for (Path entry : entries.limit(20005).toList()) {
                    if (entry.equals(from) || entry.equals(from.resolve(LOCK))) continue;
                    Files.copy(entry, path.resolve(from.relativize(entry)), java.nio.file.LinkOption.NOFOLLOW_LINKS);
                }
            }
            if (!manifest.verify(path, blocks, source.manifestSha256())) throw new IOException("解析缓存副本校验失败");
            return move(source.manifestSha256());
        }

        private ParseArtifact move(String digest) throws IOException {
            String destination = PARSED + "/" + id;
            ParseArtifact artifact = metadata(destination, digest);
            Files.setLastModifiedTime(path.resolve(LOCK), java.nio.file.attribute.FileTime.from(java.time.Instant.now()));
            Files.move(path, files.newPath(destination), StandardCopyOption.ATOMIC_MOVE);
            return artifact;
        }

        private ParseArtifact metadata(String name, String digest) {
            String markdown = Files.isRegularFile(path.resolve("markdown.md")) ? name + "/markdown.md" : null;
            return new ParseArtifact(id, paper.paperId(), paper.revision(), false, name, name + "/" + CONTENT,
                    markdown, key.originalSha256(), key.parserFingerprint(), digest);
        }

        @Override public void close() throws IOException {
            try (channel; lock) {
                // The lock follows the directory through the atomic rename.
            }
        }
    }
}
