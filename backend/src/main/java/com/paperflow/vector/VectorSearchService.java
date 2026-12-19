package com.paperflow.vector;

import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.paper.model.PaperNotFound;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.Detail;
import com.paperflow.vector.model.VectorStatus;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class VectorSearchService {
    public record Search(String query, Integer topK, String sourceId, Integer yearFrom, Integer yearTo) {
        public Search {
            query = query == null ? "" : query.strip();
            if (query.isEmpty() || query.codePointCount(0, query.length()) > 2000) {
                throw new IllegalArgumentException("搜索词须包含 1 至 2000 个字符");
            }
            topK = topK == null ? 10 : topK;
            if (topK < 1 || topK > 50) throw new IllegalArgumentException("返回条数须在 1 至 50 之间");
            sourceId = sourceId == null || sourceId.isBlank() ? null : sourceId.strip();
            if (sourceId != null && sourceId.getBytes(StandardCharsets.UTF_8).length > 128) {
                throw new IllegalArgumentException("出版来源 ID 过长");
            }
            PaperMetadata.validateYears(yearFrom, yearTo);
        }
    }

    public record Hit(String paperId, String title, String authors, long fileRevision, UUID publishedParseId,
                      String sectionTitle, String text, long startBlockSeq, long endBlockSeq, double score) {}
    public record Results(List<Hit> hits, boolean candidateLimitReached) {}
    public record Overview(Map<VectorStatus, Long> counts, String collectionName, Long collectionChunkCount) {}

    private final VectorStore store;
    private final VectorIndex index;
    private final VectorEmbedding embedding;
    private final VectorCompatibility compatibility;
    private final Supplier<VectorConfig> settings;
    private final String collection;

    public VectorSearchService(VectorStore store, VectorIndex index, VectorEmbedding embedding, VectorCompatibility compatibility,
                               Supplier<VectorConfig> settings, VectorOptions options) {
        this.store = store;
        this.index = index;
        this.embedding = embedding;
        this.compatibility = compatibility;
        this.settings = settings;
        this.collection = options.collection();
    }

    public String collection() { return collection; }

    public Map<String, Detail> details(List<String> ids) {
        if (ids.isEmpty()) return Map.of();
        return store.details(collection, ids.toArray(String[]::new)).stream()
                .collect(Collectors.toMap(Detail::paperId, Function.identity()));
    }

    public Detail detail(String id) {
        var detail = details(List.of(id)).get(id);
        if (detail == null) throw new PaperNotFound();
        return detail;
    }

    public Overview overview() {
        var counts = new EnumMap<VectorStatus, Long>(VectorStatus.class);
        for (var status : VectorStatus.values()) counts.put(status, 0L);
        store.counts(collection).forEach(row -> counts.put(row.status(), row.total()));
        Long chunks = null;
        try {
            chunks = index.count();
        } catch (VectorException unavailable) {
            // The database remains authoritative for per-paper status.
        }
        return new Overview(counts, collection, chunks);
    }

    public Results search(Search request) {
        var config = settings.get();
        if (!config.enabled()) throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭");
        compatibility.require(config);
        var vector = embedding.embed(config, List.of("Instruct: Given a scholarly search query, retrieve relevant passages from research papers.\nQuery: "
                + request.query())).get(0);
        int limit = Math.max(50, 5 * request.topK());
        var candidates = candidates(request, vector, limit);
        var hits = visible(candidates, request.topK());
        if (hits.size() < request.topK() && candidates.size() >= limit && limit < 500) {
            candidates = candidates(request, vector, 500);
            hits = visible(candidates, request.topK());
            return new Results(hits, hits.size() < request.topK() && candidates.size() >= 500);
        }
        return new Results(hits, false);
    }

    private List<VectorIndex.Candidate> candidates(Search request, float[] vector, int limit) {
        return index.search(request.query(), vector, request.sourceId(), request.yearFrom(), request.yearTo(), limit);
    }

    private List<Hit> visible(List<VectorIndex.Candidate> candidates, int limit) {
        if (candidates.isEmpty()) return List.of();
        var keys = candidates.stream().map(VectorIndex.Candidate::workId).filter(id -> !id.isBlank()).distinct().toArray(String[]::new);
        if (keys.length == 0) return List.of();
        return VisibleVectorHits.select(candidates, store.searchPapers(collection, keys), limit);
    }
}
