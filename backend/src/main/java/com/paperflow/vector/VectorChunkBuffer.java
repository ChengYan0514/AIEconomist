package com.paperflow.vector;

import com.paperflow.vector.TextChunker.Chunk;
import com.paperflow.vector.model.VectorException;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Files;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.NoSuchElementException;

final class VectorChunkBuffer implements AutoCloseable {
    private final int limit;
    private final ArrayList<Chunk> memory = new ArrayList<>();
    private long bytes;
    private int count;
    private FileChannel spool;
    private DataOutputStream output;
    private DataInputStream input;

    VectorChunkBuffer(int limit) {
        this.limit = limit;
    }

    void add(Chunk chunk) {
        if (count == 1_000_000) throw new VectorException("VECTOR_FIELD_TOO_LONG", "论文切片数超过集合字段上限");
        try {
            bytes += 64L + 2L * (chunk.sectionTitle().length() + chunk.text().length());
            if (output == null && bytes > limit) spill();
            if (output == null) memory.add(chunk);
            else write(chunk);
            count++;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    int size() { return count; }

    private void spill() throws IOException {
        var path = Files.createTempFile("paperflow-vector-", ".chunks");
        try {
            spool = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
        } catch (IOException error) {
            Files.deleteIfExists(path);
            throw error;
        }
        output = new DataOutputStream(new BufferedOutputStream(Channels.newOutputStream(spool)));
        for (var chunk : memory) write(chunk);
        memory.clear();
    }

    private void write(Chunk chunk) throws IOException {
        output.writeUTF(chunk.sectionTitle());
        output.writeUTF(chunk.text());
        output.writeLong(chunk.startBlockSeq());
        output.writeLong(chunk.endBlockSeq());
    }

    Iterator<Chunk> chunks() {
        if (spool == null) return memory.iterator();
        try {
            output.flush();
            spool.position(0);
            input = new DataInputStream(new BufferedInputStream(Channels.newInputStream(spool)));
            return new Iterator<>() {
                private int remaining = count;
                @Override public boolean hasNext() { return remaining > 0; }
                @Override public Chunk next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    try {
                        var chunk = new Chunk(input.readUTF(), input.readUTF(), input.readLong(), input.readLong());
                        if (--remaining == 0) input.close();
                        return chunk;
                    } catch (IOException error) {
                        throw new UncheckedIOException(error);
                    }
                }
            };
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    @Override public void close() {
        memory.clear();
        closeStream(spool);
    }

    private static void closeStream(Closeable stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException error) {
            LoggerFactory.getLogger(VectorChunkBuffer.class).warn("Could not close vector chunk spool", error);
        }
    }
}
