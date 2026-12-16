package com.paperflow.vector;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

public final class TextChunker {
    public record Block(long sequence, String type, String text) {}
    public record Chunk(String sectionTitle, String text, long startBlockSeq, long endBlockSeq) {}
    public record Result(List<Chunk> chunks, String contentHash) {}

    private static final int HARD_LIMIT = 2600;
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
        var section = new Section("");
        for (Block block : blocks) {
            if (block.type() == null || block.text() == null) continue;
            String type = block.type().strip().toLowerCase(Locale.ROOT);
            String body = "table".equals(type) ? TABLE_TAGS.matcher(block.text()).replaceAll(" ") : block.text();
            String text = SPACE.matcher(body).replaceAll(" ").strip();
            if (text.isEmpty()) continue;
            if (HEADINGS.contains(type)) {
                append(section, chunks);
                if (REFERENCES.matcher(text).matches()) return result(chunks);
                section = new Section(text.equalsIgnoreCase("abstract") ? "abstract" : truncateTitle(text));
            } else if (BODY.contains(type) || validCaption(type, text)) {
                if ("abstract".equals(type) && !"abstract".equals(section.title)) {
                    append(section, chunks);
                    section = new Section("abstract");
                }
                section.add(text, block.sequence());
            }
        }
        append(section, chunks);
        return result(chunks);
    }

    private static boolean validCaption(String type, String text) {
        return CAPTIONS.contains(type) && text.codePointCount(0, text.length()) >= 20 && !PATH.matcher(text).matches();
    }

    private void append(Section section, List<Chunk> output) {
        int[] text = section.text.codePoints().toArray();
        for (int start = 0; start < text.length;) {
            int end = boundary(section, text, start);
            if (text.length - end < 120 && text.length - start <= HARD_LIMIT) end = text.length;
            int left = start;
            int right = end;
            while (left < right && text[left] == ' ') left++;
            while (right > left && text[right - 1] == ' ') right--;
            if (left < right) {
                output.add(new Chunk(section.title, new String(text, left, right - left),
                        section.sequences.floorEntry(left).getValue(),
                        section.sequences.floorEntry(right - 1).getValue()));
            }
            if (end == text.length) break;
            start = Math.max(start + 1, right - overlap);
        }
    }

    private int boundary(Section section, int[] text, int start) {
        int end = Math.min(start + target, text.length);
        if (end == text.length) return end;
        int lower = start + Math.max(overlap + 1, target * 4 / 5);
        Integer block = section.sequences.floorKey(end);
        if (block != null && block >= lower) return block;
        for (int i = end; i >= lower; i--) {
            if (text[i] == ' ' && ".!?;。！？".indexOf(text[i - 1]) >= 0) return i;
        }
        for (int i = end; i >= lower; i--) {
            if (text[i] == ' ') return i;
        }
        return end;
    }

    private static String truncateTitle(String title) {
        byte[] bytes = title.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 2048) return title;
        int end = 2048;
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return new String(Arrays.copyOf(bytes, end), StandardCharsets.UTF_8);
    }

    private static Result result(List<Chunk> chunks) {
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            for (Chunk chunk : chunks) {
                digest(md5, chunk.sectionTitle());
                digest(md5, chunk.text());
                md5.update(ByteBuffer.allocate(16).putLong(chunk.startBlockSeq()).putLong(chunk.endBlockSeq()).array());
            }
            return new Result(List.copyOf(chunks), HexFormat.of().formatHex(md5.digest()));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void digest(MessageDigest md5, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        md5.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        md5.update(bytes);
    }

    private static final class Section {
        final String title;
        final StringBuilder text = new StringBuilder();
        final TreeMap<Integer, Long> sequences = new TreeMap<>();
        int length;

        Section(String title) {
            this.title = title;
        }

        void add(String value, long sequence) {
            if (length > 0) {
                text.append(' ');
                length++;
            }
            sequences.put(length, sequence);
            text.append(value);
            length += value.codePointCount(0, value.length());
        }
    }
}
