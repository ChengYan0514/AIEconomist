package com.paperflow.vector;

import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.EmbeddingVectors;
import com.paperflow.vector.model.VectorException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class VectorCompatibility {
    private final VectorIndex index;
    private final VectorEmbedding embedding;
    private record Probe(CompletableFuture<Void> completion, boolean owner) {}
    private final Map<VectorConfig, CompletableFuture<Void>> running = new HashMap<>();
    private final Map<VectorConfig, Instant> verified = new HashMap<>();
    private long generation;

    public VectorCompatibility(VectorIndex index, VectorEmbedding embedding) {
        this.index = index;
        this.embedding = embedding;
    }

    public void require(VectorConfig config) {
        check(config, false);
    }

    public void verify(VectorConfig config) {
        check(config, true);
    }

    public synchronized long generation() {
        return generation;
    }

    public synchronized void invalidate() {
        generation++;
        running.clear();
        verified.clear();
    }

    private synchronized Probe acquire(VectorConfig config, boolean refresh) {
        var inFlight = running.get(config);
        if (inFlight != null) return new Probe(inFlight, false);
        var now = Instant.now();
        verified.values().removeIf(expires -> !now.isBefore(expires));
        if (!refresh && verified.containsKey(config)) return new Probe(CompletableFuture.completedFuture(null), false);
        verified.remove(config);
        var result = new CompletableFuture<Void>();
        running.put(config, result);
        return new Probe(result, true);
    }

    private void check(VectorConfig config, boolean refresh) {
        var probe = acquire(config, refresh);
        if (probe.owner()) {
            try {
                probe(config);
                finish(config, probe.completion(), null);
            } catch (RuntimeException | Error error) {
                finish(config, probe.completion(), error);
            }
        }
        try {
            probe.completion().join();
        } catch (CompletionException error) {
            if (error.getCause() instanceof RuntimeException failure) throw failure;
            if (error.getCause() instanceof Error failure) throw failure;
            throw error;
        }
    }

    private synchronized void finish(VectorConfig config, CompletableFuture<Void> result, Throwable error) {
        if (running.remove(config, result) && error == null) {
            verified.put(config, Instant.now().plus(Duration.ofMinutes(10)));
        }
        if (error == null) result.complete(null);
        else result.completeExceptionally(error);
    }

    private void probe(VectorConfig config) {
        index.checkSchema();
        var samples = index.samples();
        if (samples.isEmpty()) {
            embedding.embed(config, List.of("A published scholarly passage."));
        } else {
            var vectors = embedding.embed(config, samples.stream().map(VectorIndex.Sample::text).toList());
            for (int i = 0; i < samples.size(); i++) {
                var stored = samples.get(i).vector();
                if (stored == null || samples.get(i).text().isBlank() || EmbeddingVectors.cosine(vectors.get(i), stored) < 0.995) {
                    throw new VectorException("EMBEDDING_INCOMPATIBLE", "嵌入模型与集合存量向量不兼容，余弦相似度须达到 0.995");
                }
            }
        }
    }
}
