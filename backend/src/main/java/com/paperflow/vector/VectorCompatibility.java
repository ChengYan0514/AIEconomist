package com.paperflow.vector;

import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.EmbeddingVectors;
import com.paperflow.vector.model.VectorException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class VectorCompatibility {
    private final VectorIndex index;
    private final VectorEmbedding embedding;
    private record Verification(VectorConfig config, Instant expiresAt, long generation) {}
    private final AtomicLong generation = new AtomicLong();
    private volatile Verification verified;

    public VectorCompatibility(VectorIndex index, VectorEmbedding embedding) {
        this.index = index;
        this.embedding = embedding;
    }

    public synchronized void require(VectorConfig config) {
        var cached = verified;
        if (cached != null && config.equals(cached.config()) && cached.generation() == generation.get()
                && Instant.now().isBefore(cached.expiresAt())) return;
        verify(config);
    }

    public void invalidate() {
        generation.incrementAndGet();
        verified = null;
    }

    public synchronized void verify(VectorConfig config) {
        long revision = generation.get();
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
        verified = new Verification(config, Instant.now().plus(Duration.ofMinutes(10)), revision);
    }
}
