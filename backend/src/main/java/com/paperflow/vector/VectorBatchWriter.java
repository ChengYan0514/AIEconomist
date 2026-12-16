package com.paperflow.vector;

import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.VectorPipeline.Work;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;

import java.util.ArrayDeque;
import java.util.ArrayList;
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
    private final VectorOptions options;
    private final ExecutorService embed;
    private final ExecutorService writes;

    VectorBatchWriter(VectorIndex index, VectorEmbedding embedding, VectorOptions options) {
        this.index = index;
        this.embedding = embedding;
        this.options = options;
        this.embed = Executors.newFixedThreadPool(options.embedConcurrency());
        this.writes = Executors.newFixedThreadPool(options.upsertConcurrency());
    }

    private record Slice(Work work, int index) {
        TextChunker.Chunk chunk() { return work.chunks.chunks().get(index); }

        VectorIndex.Row row(float[] vector) {
            var paper = work.paper;
            var chunk = chunk();
            String doi = PaperMetadata.doi(paper.doi());
            return new VectorIndex.Row(work.prefix + String.format(Locale.ROOT, "%06d", index), paper.paperId(),
                    paper.sourceId() == null ? "" : paper.sourceId(), doi == null ? "" : doi, paper.year() == null ? 0 : paper.year(),
                    chunk.sectionTitle(), chunk.text(), vector, new long[]{chunk.startBlockSeq(), chunk.endBlockSeq()});
        }
    }

    void write(List<Work> work, VectorConfig config, BooleanSupplier current) {
        var slices = work.stream().flatMap(item -> IntStream.range(0, item.chunks.chunks().size())
                .mapToObj(i -> new Slice(item, i))).iterator();
        var encodes = new ArrayDeque<CompletableFuture<List<Encoded>>>();
        var upserts = new ArrayDeque<CompletableFuture<Void>>();
        var ready = new ArrayList<Encoded>();
        while (slices.hasNext() || !encodes.isEmpty()) {
            while (slices.hasNext() && encodes.size() < options.embedConcurrency()) {
                var batch = new ArrayList<Slice>();
                while (slices.hasNext() && batch.size() < options.embedBatchSize()) batch.add(slices.next());
                encodes.add(CompletableFuture.supplyAsync(() -> encode(batch, config, current), embed));
            }
            for (var encoded : encodes.removeFirst().join()) {
                ready.add(encoded);
                if (ready.size() >= options.upsertBatchSize()) {
                    submit(ready, upserts, current);
                    ready.clear();
                }
            }
        }
        if (!ready.isEmpty()) submit(ready, upserts, current);
        upserts.forEach(CompletableFuture::join);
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
        if (upserts.size() >= options.upsertConcurrency()) upserts.removeFirst().join();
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
            index.upsert(rows);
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
        embed.shutdownNow();
        writes.shutdownNow();
    }
}
