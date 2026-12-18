package com.paperflow.vector;

import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.VectorPipeline.Work;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

final class VectorBatchWriter implements AutoCloseable {
    private final VectorIndex index;
    private final VectorEmbedding embedding;
    private final ExecutorService embed;
    private final ExecutorService writes;
    private final int embedConcurrency;
    private final int writeConcurrency;
    private final int embedBatch;
    private final int writeBatch;

    VectorBatchWriter(VectorIndex index, VectorEmbedding embedding, VectorOptions options) {
        this.index = index;
        this.embedding = embedding;
        // Budget for dense float JSON, escaped text, scalars, and the in-memory row.
        int slots = options.bufferBytes() / (96 * 1024);
        embedConcurrency = Math.min(options.embedConcurrency(), slots / 3);
        writeConcurrency = Math.min(options.upsertConcurrency(), slots / 3);
        int rowsPerBatch = slots / (embedConcurrency + writeConcurrency + 1);
        embedBatch = Math.min(options.embedBatchSize(), rowsPerBatch);
        writeBatch = Math.min(options.upsertBatchSize(), rowsPerBatch);
        this.embed = Executors.newFixedThreadPool(embedConcurrency);
        this.writes = Executors.newFixedThreadPool(writeConcurrency);
    }

    private record Slice(Work work, int index, TextChunker.Chunk chunk) {

        VectorIndex.Row row(float[] vector) {
            var paper = work.paper;
            var chunk = chunk();
            String doi = PaperMetadata.doi(paper.doi());
            return new VectorIndex.Row(work.prefix + String.format(Locale.ROOT, "%06d", index), paper.paperId(),
                    paper.sourceId() == null ? "" : paper.sourceId(), doi == null ? "" : doi, paper.year() == null ? 0 : paper.year(),
                    chunk.sectionTitle(), chunk.text(), vector, new long[]{chunk.startBlockSeq(), chunk.endBlockSeq()});
        }
    }

    private static final class Slices implements Iterator<Slice> {
        private final Iterator<Work> papers;
        private Iterator<TextChunker.Chunk> chunks = Collections.emptyIterator();
        private Work work;
        private int ordinal;

        Slices(Iterator<Work> papers) { this.papers = papers; }

        @Override public boolean hasNext() {
            while (!chunks.hasNext() && papers.hasNext()) {
                work = papers.next();
                chunks = work.chunks.chunks();
                ordinal = 0;
            }
            return chunks.hasNext();
        }

        @Override public Slice next() {
            if (!hasNext()) throw new NoSuchElementException();
            return new Slice(work, ordinal++, chunks.next());
        }
    }

    void write(Iterator<Work> work, VectorConfig config, BooleanSupplier current) {
        var slices = new Slices(work);
        var encodes = new ArrayDeque<CompletableFuture<List<Encoded>>>();
        var upserts = new ArrayDeque<CompletableFuture<Void>>();
        var ready = new ArrayList<Encoded>(writeBatch);
        try {
            while (slices.hasNext() || !encodes.isEmpty()) {
                requireCurrent(current);
                while (encodes.size() < embedConcurrency && slices.hasNext()) {
                    var batch = new ArrayList<Slice>(embedBatch);
                    while (batch.size() < embedBatch && slices.hasNext()) batch.add(slices.next());
                    encodes.add(CompletableFuture.supplyAsync(() -> encode(batch, config, current), embed));
                }
                for (var encoded : takeCompleted(encodes)) {
                    ready.add(encoded);
                    if (ready.size() == writeBatch) {
                        submit(ready, upserts, current);
                        ready.clear();
                    }
                }
            }
            if (!ready.isEmpty()) submit(ready, upserts, current);
            while (!upserts.isEmpty()) upserts.removeFirst().join();
        } finally {
            // Joining the handled futures also drains later sub-batches when an earlier join fails.
            encodes.forEach(future -> future.handle((result, error) -> null).join());
            upserts.forEach(future -> future.handle((result, error) -> null).join());
        }
    }

    private static List<Encoded> takeCompleted(ArrayDeque<CompletableFuture<List<Encoded>>> pending) {
        CompletableFuture.anyOf(pending.toArray(CompletableFuture[]::new)).handle((result, error) -> null).join();
        var completed = pending.stream().filter(CompletableFuture::isDone).findFirst().orElseThrow();
        pending.remove(completed);
        return completed.join();
    }

    private List<Encoded> encode(List<Slice> batch, VectorConfig config, BooleanSupplier current) {
        var active = batch.stream().filter(slice -> slice.work().error == null).toList();
        if (active.isEmpty()) return List.of();
        try {
            var vectors = retry(() -> {
                requireCurrent(current);
                return embedding.embed(config, active.stream().map(slice -> slice.chunk().text()).toList());
            });
            return IntStream.range(0, active.size()).mapToObj(i -> new Encoded(active.get(i), vectors.get(i))).toList();
        } catch (VectorException error) {
            if (error.inputFailure() && active.size() > 1) {
                int middle = active.size() / 2;
                var split = new ArrayList<>(encode(active.subList(0, middle), config, current));
                split.addAll(encode(active.subList(middle, active.size()), config, current));
                return split;
            }
            active.forEach(slice -> slice.work().error = error);
            return List.of();
        }
    }

    private void submit(List<Encoded> batch, ArrayDeque<CompletableFuture<Void>> upserts, BooleanSupplier current) {
        if (upserts.size() >= writeConcurrency) upserts.removeFirst().join();
        var copied = List.copyOf(batch);
        upserts.add(CompletableFuture.runAsync(() -> upsert(copied, current), writes));
    }

    private void upsert(List<Encoded> batch, BooleanSupplier current) {
        var active = batch.stream().filter(slice -> slice.slice().work().error == null).toList();
        if (active.isEmpty()) return;
        try {
            var rows = active.stream().map(slice -> slice.slice().row(slice.vector())).toList();
            requireCurrent(current);
            active.forEach(slice -> slice.slice().work().wrote = true);
            retry(() -> {
                requireCurrent(current);
                try {
                    index.upsert(rows);
                } catch (VectorException error) {
                    if (error.transientFailure()) active.forEach(slice -> slice.slice().work().ambiguousWrite = true);
                    throw error;
                }
                return null;
            });
        } catch (VectorException error) {
            active.forEach(slice -> slice.slice().work().error = error);
        }
    }

    static void requireCurrent(BooleanSupplier current) {
        if (!current.getAsBoolean()) {
            throw new VectorException("VECTOR_SETTINGS_CHANGED", "向量服务配置已更新，可重新提交");
        }
    }

    private static <T> T retry(Supplier<T> request) {
        for (int attempt = 0; ; attempt++) {
            try {
                return request.get();
            } catch (VectorException error) {
                if (attempt == 2 || !error.transientFailure()) throw error;
            }
        }
    }

    private record Encoded(Slice slice, float[] vector) {}

    @Override public void close() {
        embed.shutdown();
        writes.shutdown();
    }
}
