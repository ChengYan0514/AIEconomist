package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ContentBlock;
import com.paperflow.fulltext.Sha256;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ArtifactManifest {
    static final String LOCK = ".paperflow-writer";
    static final String MANIFEST = ".paperflow-manifest.json";
    private static final String BLOCKS = ".paperflow-blocks.jsonl";
    private final ObjectMapper json;

    ArtifactManifest(ObjectMapper json) {
        this.json = json;
    }

    String write(Path root, List<ContentBlock> blocks) throws IOException {
        try (var output = Files.newOutputStream(root.resolve(BLOCKS), java.nio.file.StandardOpenOption.CREATE_NEW)) {
            writeBlocks(output, blocks);
        }
        byte[] bytes = describe(root, blocks);
        Files.write(root.resolve(MANIFEST), bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
        return Sha256.read(new java.io.ByteArrayInputStream(bytes));
    }

    boolean verify(Path root, List<ContentBlock> blocks, String expected) throws IOException {
        Path manifest = root.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
        byte[] actual = describe(root, blocks);
        if (Files.size(manifest) != actual.length) return false;
        return java.util.Arrays.equals(actual, Files.readAllBytes(manifest))
                && expected.equals(Sha256.read(new java.io.ByteArrayInputStream(actual)));
    }

    private byte[] describe(Path root, List<ContentBlock> blocks) throws IOException {
        var files = new TreeMap<String, String>();
        try (var discovered = Files.walk(root)) {
            var entries = discovered.limit(20005).toList();
            if (entries.size() >= 20005) throw new IOException("解析产物包含过多文件");
            long remaining = 1100L * 1024 * 1024;
            for (Path path : entries) {
                if (Files.isSymbolicLink(path)) throw new IOException("解析产物含符号链接");
                if (Files.isDirectory(path)) continue;
                if (!Files.isRegularFile(path)) throw new IOException("解析产物包含无效文件");
                String relative = root.relativize(path).toString();
                if (relative.equals(MANIFEST) || relative.equals(LOCK)) continue;
                remaining -= Files.size(path);
                if (remaining < 0) throw new IOException("解析产物超出大小限制");
                files.put(relative, Sha256.read(Files.newInputStream(path)));
            }
        }
        String normalized = blockDigest(blocks);
        if (!normalized.equals(files.get(BLOCKS))) throw new IOException("规范化内容块摘要不匹配");
        return json.writeValueAsBytes(new Manifest(files, normalized, blocks.size()));
    }

    String blockDigest(List<ContentBlock> blocks) throws IOException {
        var digest = Sha256.digest();
        try (var output = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            writeBlocks(output, blocks);
        }
        return Sha256.hex(digest);
    }

    private void writeBlocks(OutputStream output, List<ContentBlock> blocks) throws IOException {
        for (ContentBlock block : blocks) {
            var fields = json.createArrayNode().add(block.sequence()).add(block.type()).add(block.text())
                    .add(block.page()).add(block.imagePath());
            fields.add(canonical(json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(block.attributes())));
            output.write(json.writeValueAsBytes(fields));
            output.write('\n');
        }
    }

    private com.fasterxml.jackson.databind.JsonNode canonical(com.fasterxml.jackson.databind.JsonNode value) {
        if (value.isObject()) {
            var sorted = new TreeMap<String, com.fasterxml.jackson.databind.JsonNode>();
            value.fields().forEachRemaining(field -> sorted.put(field.getKey(), canonical(field.getValue())));
            var object = json.createObjectNode();
            sorted.forEach(object::set);
            return object;
        }
        if (value.isArray()) {
            var array = json.createArrayNode();
            value.forEach(item -> array.add(canonical(item)));
            return array;
        }
        if (value.isNumber()) return com.fasterxml.jackson.databind.node.DecimalNode.valueOf(value.decimalValue().stripTrailingZeros());
        return value;
    }

    private record Manifest(Map<String, String> files, String blockSha256, int blockCount) {}
}
