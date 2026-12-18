package com.paperflow.vector;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Iterator;
import java.util.function.Consumer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class TextChunker {
    public record Block(long sequence, String type, String text) {}
    public record Chunk(String sectionTitle, String text, long startBlockSeq, long endBlockSeq) {}
    public record Result(List<Chunk> chunks, String contentHash) {}

    static final int HARD_LIMIT = 2600;
    private static final Set<String> HEADINGS = Set.of("title", "section_title", "heading");
    private static final Set<String> BODY = Set.of("text", "paragraph", "list", "list_item", "abstract");
    private static final Set<String> CAPTIONS = Set.of("table", "image", "figure", "equation", "interline_equation");
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern TABLE_TAGS = Pattern.compile("(?is)</?(?:table|thead|tbody|tfoot|tr|td|th|caption|br|p|span|b|i)\\b[^>]*>");
    private static final Pattern REFERENCES = Pattern.compile(
            "^(?:(?:[0-9]+[.．、):]?)+\\s*)?(?:references|bibliography)[:.]?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATH = Pattern.compile(
            "(?i)(?:https?://\\S+|[/\\\\]\\S+|\\S+\\.(?:png|jpe?g|gif|svg|webp|tiff?|pdf|html?))");

    private final int target;
    private final int overlap;

    public TextChunker(int target, int overlap) {
        if (overlap < 0 || overlap >= target || target > HARD_LIMIT) {
            throw new IllegalArgumentException("向量切片长度须满足 0 ≤ overlap < target ≤ 2600");
        }
        this.target = target;
        this.overlap = overlap;
    }

    public Result chunk(List<Block> blocks) {
        var chunks = new ArrayList<Chunk>();
        String hash = chunk(blocks.iterator(), chunks::add);
        return new Result(List.copyOf(chunks), hash);
    }

    String chunk(Iterator<Block> blocks, Consumer<Chunk> output) {
        var digest = newDigest();
        var section = new ChunkSection("", target, overlap);
        Consumer<Chunk> emit = chunk -> {
            digest(digest, chunk.sectionTitle());
            digest(digest, chunk.text());
            digest.update(ByteBuffer.allocate(16).putLong(chunk.startBlockSeq()).putLong(chunk.endBlockSeq()).array());
            output.accept(chunk);
        };
        while (blocks.hasNext()) {
            Block block = blocks.next();
            if (block.type() == null || block.text() == null) continue;
            String type = block.type().strip().toLowerCase(Locale.ROOT);
            String body = "table".equals(type) ? TABLE_TAGS.matcher(block.text()).replaceAll(" ") : block.text();
            String text = SPACE.matcher(body).replaceAll(" ").strip();
            if (text.isEmpty()) continue;
            if (HEADINGS.contains(type)) {
                section.finish(emit);
                if (REFERENCES.matcher(text).matches()) break;
                section = new ChunkSection(text.equalsIgnoreCase("abstract") ? "abstract" : truncateTitle(text), target, overlap);
            } else if (BODY.contains(type) || validCaption(type, text)) {
                if ("abstract".equals(type) && !"abstract".equals(section.title())) {
                    section.finish(emit);
                    section = new ChunkSection("abstract", target, overlap);
                }
                section.add(text, block.sequence(), emit);
            }
        }
        section.finish(emit);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static boolean validCaption(String type, String text) {
        return CAPTIONS.contains(type) && text.codePointCount(0, text.length()) >= 20 && !PATH.matcher(text).matches();
    }

    private static String truncateTitle(String title) {
        byte[] bytes = title.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 2048) return title;
        int end = 2048;
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return new String(Arrays.copyOf(bytes, end), StandardCharsets.UTF_8);
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void digest(MessageDigest md5, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        md5.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        md5.update(bytes);
    }

}
