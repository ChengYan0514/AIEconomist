package com.paperflow.adapters.files;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ContentBlock;
import com.paperflow.fulltext.ParseArtifact;
import com.paperflow.fulltext.ParsedContent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MineruContent implements ParsedContent {
    private static final long MAX_JSON_BYTES = 32L * 1024 * 1024;
    private static final int MAX_BLOCKS = 50000;
    private final FileStorage files;
    private final ObjectMapper json;

    public MineruContent(FileStorage files, ObjectMapper json) {
        this.files = files;
        this.json = json;
    }

    @Override
    public List<ContentBlock> read(ParseArtifact artifact) throws IOException {
        Path path = files.read(artifact.contentPath());
        if (Files.size(path) > MAX_JSON_BYTES) throw new IOException("解析 JSON 超过 32 MiB");
        var blocks = new ArrayList<ContentBlock>();
        String field = contentField(path);
        try (var input = json.getFactory().createParser(path.toFile()).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)) {
            if (input.nextToken() == JsonToken.START_OBJECT) {
                while (input.nextToken() == JsonToken.FIELD_NAME) {
                    String name = input.currentName();
                    input.nextToken();
                    if (name.equals(field)) break;
                    input.skipChildren();
                }
            }
            if (input.currentToken() != JsonToken.START_ARRAY) throw new IOException("解析产物缺少有效内容块");
            while (input.nextToken() != JsonToken.END_ARRAY) {
                if (input.currentToken() != JsonToken.START_OBJECT) throw new IOException("解析产物中存在无效内容块");
                JsonNode node = json.readTree(input);
                if ("pages".equals(field)) {
                    appendPage(node, blocks);
                } else {
                    appendBlock(node, blocks, null);
                }
            }
        }
        if (blocks.isEmpty()) throw new IOException("解析产物缺少有效内容块");
        return List.copyOf(blocks);
    }

    private String contentField(Path path) throws IOException {
        var aliases = List.of("content_list", "content", "blocks", "items");
        int best = aliases.size();
        boolean pages = false;
        try (JsonParser input = json.getFactory().createParser(path.toFile()).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)) {
            var root = input.nextToken();
            if (root == JsonToken.START_ARRAY) {
                input.skipChildren();
            } else if (root == JsonToken.START_OBJECT) {
                while (input.nextToken() == JsonToken.FIELD_NAME) {
                    String name = input.currentName();
                    var value = input.nextToken();
                    if ("pages".equals(name)) pages = true;
                    int priority = aliases.indexOf(name);
                    if (priority >= 0 && priority < best && value == JsonToken.START_ARRAY) best = priority;
                    input.skipChildren();
                }
            } else {
                throw new IOException("解析产物的 JSON 格式无效");
            }
            if (input.nextToken() != null) throw new IOException("解析产物含多余的 JSON");
        }
        return pages ? "pages" : best < aliases.size() ? aliases.get(best) : null;
    }

    private void appendPage(JsonNode page, List<ContentBlock> blocks) throws IOException {
        JsonNode pageIndex = page.path("page_idx");
        JsonNode items = page.path("blocks");
        if (!pageIndex.isIntegralNumber() || !pageIndex.canConvertToInt() || pageIndex.asInt() < 0 || !items.isArray()) {
            throw new IOException("MinerU 4.1 的页码或内容块无效");
        }
        for (JsonNode item : items) appendBlock(item, blocks, pageIndex.asInt());
    }

    private void appendBlock(JsonNode item, List<ContentBlock> blocks, Integer page) throws IOException {
        if (!item.isObject() || blocks.size() == MAX_BLOCKS) throw new IOException("解析产物内容块无效或超过上限");
        int sequence = blocks.size();
        blocks.add(page == null ? block(item, sequence) : structuredBlock(item, sequence, page));
    }

    private ContentBlock structuredBlock(JsonNode item, int sequence, int page) {
        String raw = item.path("type").asText();
        String type = type(raw, item);
        var attributes = json.createObjectNode().put("mineruType", raw);
        for (String key : List.of("bbox", "level", "captions", "footnotes", "continues_prev", "continues_next")) {
            if (item.hasNonNull(key)) attributes.set(key, item.get(key));
        }
        String image = imagePath(field(item, "image_source"));
        String text = field(item, "content", "text", "items");
        if ("table".equals(type) && text != null) attributes.put("tableHtml", text);
        if (image != null && ("table".equals(type) || "image".equals(type))) {
            text = field(item, "captions");
        }
        return new ContentBlock(sequence, type, text, page, image, attributes.toString());
    }

    private ContentBlock block(JsonNode item, int sequence) {
        String format = field(item, "type", "block_type", "category");
        String type = type(format == null ? "" : format.toLowerCase(Locale.ROOT), item);
        var attributes = json.createObjectNode();
        for (String key : List.of("bbox", "pdf_bbox", "text_level", "title_level", "image_caption", "img_caption",
                "image_footnote", "img_footnote", "table_caption", "table_footnote", "table_body", "format", "sub_type")) {
            if (item.hasNonNull(key)) attributes.set(key, item.get(key));
        }
        String body = field(item, "text", "content", "latex", "md", "list_items", "table_caption", "image_caption", "img_caption", "table_body");
        int page = 0;
        for (String key : List.of("page_idx", "pdf_page", "page_id", "page")) {
            if (item.hasNonNull(key)) { page = Math.max(0, item.get(key).asInt(0)); break; }
        }
        String image = imagePath(field(item, "img_path", "image_path"));
        return new ContentBlock(sequence, type, body, page, image, attributes.toString());
    }

    private static String type(String raw, JsonNode item) {
        if (List.of("header", "footer", "page_header", "page_footer", "page_number", "aside_text",
                "page_aside_text", "discarded").contains(raw)) return "discarded";
        if (raw.contains("title") || item.hasNonNull("text_level")) return "title";
        if (raw.contains("table")) return "table";
        if (raw.contains("image") || raw.contains("figure") || raw.equals("chart")) return "image";
        if (raw.contains("equation") || raw.contains("formula")) return "equation";
        if (raw.contains("ref") || "ref_text".equals(item.path("sub_type").asText())) return "reference";
        if (raw.contains("footnote")) return "page_footnote";
        return "text";
    }

    private static String field(JsonNode item, String... names) {
        for (String name : names) {
            JsonNode node = item.path(name);
            if (node.isTextual() && !node.asText().isBlank()) return node.asText();
            if (node.isObject()) {
                String content = field(node, "content", "text", "items");
                if (content != null) return content;
            } else if (node.isArray() && !node.isEmpty()) {
                List<String> values = new ArrayList<>();
                node.forEach(value -> {
                    String content = value.isTextual() ? value.asText() : field(value, "content", "text", "items");
                    if (content != null && !content.isBlank()) values.add(content);
                });
                if (!values.isEmpty()) return String.join("\n", values);
            }
        }
        return null;
    }

    private static String imagePath(String image) {
        if (image == null) return null;
        if (image.contains("\\") || image.indexOf('\0') >= 0) throw new IllegalArgumentException("解析产物图片路径无效");
        var path = Path.of(image).normalize();
        if (path.isAbsolute() || path.startsWith("..") || path.toString().isBlank()) {
            throw new IllegalArgumentException("解析产物图片路径无效");
        }
        return path.toString();
    }
}
