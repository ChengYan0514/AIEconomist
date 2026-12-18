package com.paperflow.vector;

import com.paperflow.vector.TextChunker.Chunk;

import java.util.TreeMap;
import java.util.function.Consumer;

final class ChunkSection {
    private final String title;
    private final int target;
    private final int overlap;
    // Keep enough lookahead to decide the boundary and the short-tail merge.
    private final int[] text = new int[TextChunker.HARD_LIMIT + 120];
    private final TreeMap<Long, Long> sequences = new TreeMap<>();
    private long offset;
    private int size;
    private boolean started;

    ChunkSection(String title, int target, int overlap) {
        this.title = title;
        this.target = target;
        this.overlap = overlap;
    }

    String title() { return title; }

    void add(String value, long sequence, Consumer<Chunk> emit) {
        if (started) put(' ', emit);
        started = true;
        sequences.put(offset + size, sequence);
        var points = value.codePoints().iterator();
        while (points.hasNext()) put(points.nextInt(), emit);
    }

    void finish(Consumer<Chunk> emit) {
        while (size > 0) cut(emit);
    }

    private void put(int point, Consumer<Chunk> emit) {
        text[size++] = point;
        if (size == text.length) cut(emit);
    }

    private void cut(Consumer<Chunk> emit) {
        int end = boundary();
        if (size - end < 120 && size <= TextChunker.HARD_LIMIT) end = size;
        int left = 0;
        int right = end;
        while (left < right && text[left] == ' ') left++;
        while (right > left && text[right - 1] == ' ') right--;
        if (left < right) {
            emit.accept(new Chunk(title, new String(text, left, right - left),
                    sequences.floorEntry(offset + left).getValue(), sequences.floorEntry(offset + right - 1).getValue()));
        }
        int next = end == size ? size : Math.max(1, right - overlap);
        size -= next;
        offset += next;
        System.arraycopy(text, next, text, 0, size);
        var previous = sequences.floorEntry(offset);
        if (previous != null) sequences.headMap(previous.getKey(), false).clear();
    }

    private int boundary() {
        int end = Math.min(target, size);
        if (end == size) return end;
        int lower = Math.max(overlap + 1, target * 4 / 5);
        Long block = sequences.floorKey(offset + end);
        if (block != null && block >= offset + lower) return (int) (block - offset);
        for (int i = end; i >= lower; i--) {
            if (text[i] == ' ' && ".!?;。！？".indexOf(text[i - 1]) >= 0) return i;
        }
        for (int i = end; i >= lower; i--) {
            if (text[i] == ' ') return i;
        }
        return end;
    }
}
