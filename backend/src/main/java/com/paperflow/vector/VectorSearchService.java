package com.paperflow.vector;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.paper.model.PaperFilter;
import com.paperflow.paper.model.PaperNotFound;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.Detail;
import com.paperflow.vector.model.VectorRows.SearchPaper;
import com.paperflow.vector.model.VectorStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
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
            PaperFilter.validateYears(yearFrom, yearTo);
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
    private final VectorCleanup cleanup;
    private final ServiceSettingsService settings;
    private final TransactionTemplate transactions;
    private final AuditLog audit;
    private final String collection;

    public VectorSearchService(VectorStore store, VectorIndex index, VectorEmbedding embedding, VectorCompatibility compatibility,
                               VectorCleanup cleanup, ServiceSettingsService settings, TransactionTemplate transactions,
                               AuditLog audit, VectorOptions options) {
        this.store = store;
        this.index = index;
        this.embedding = embedding;
        this.compatibility = compatibility;
        this.cleanup = cleanup;
        this.settings = settings;
        this.transactions = transactions;
        this.audit = audit;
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

    public Detail remove(String id, String actor) {
        var detail = transactions.execute(status -> {
            String[] ids = {id};
            if (store.lockPapers(ids).isEmpty()) throw new PaperNotFound();
            var paper = store.snapshots(ids).get(0);
            store.remove(id, paper.snapshotHash(), collection);
            var canceled = store.cancelPaper(id);
            canceled.forEach(item -> cleanup.recover(item, paper.snapshotHash()));
            audit.record(actor, "PAPER_VECTOR_REMOVE", "PAPER", id, AuditOutcome.SUCCEEDED, Map.of("canceledItems", canceled.size()));
            return detail(id);
        });
        cleanup.request();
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
        var config = settings.current().vector();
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
        var owners = new HashMap<String, List<SearchPaper>>();
        for (SearchPaper paper : store.searchPapers(collection, keys)) {
            addOwner(owners, paper.paperId(), paper);
            if ("LEGACY".equals(paper.source()) && paper.matchedWorkId() != null && !paper.paperId().equals(paper.matchedWorkId())) {
                addOwner(owners, paper.matchedWorkId(), paper);
            }
        }
        var result = new ArrayList<Hit>();
        var seen = new java.util.HashSet<String>();
        for (var candidate : candidates) {
            var matching = owners.getOrDefault(candidate.workId(), List.of()).stream()
                    .filter(paper -> matches(paper, candidate)).limit(2).toList();
            if (matching.size() != 1 || !seen.add(candidate.id())) continue;
            var paper = matching.get(0);
            result.add(new Hit(paper.paperId(), paper.title(), paper.authors(), paper.revision(), paper.publishedParseId(),
                    candidate.section(), candidate.text(), candidate.start(), candidate.end(), candidate.score()));
            if (result.size() == limit) break;
        }
        return List.copyOf(result);
    }

    private static void addOwner(Map<String, List<SearchPaper>> owners, String key, SearchPaper paper) {
        owners.computeIfAbsent(key, ignored -> new ArrayList<>()).add(paper);
    }

    private static boolean matches(SearchPaper paper, VectorIndex.Candidate candidate) {
        String prefix = paper.chunkPrefix();
        if (prefix == null || !candidate.id().startsWith(prefix)) return false;
        String index = candidate.id().substring(prefix.length());
        return index.matches("[0-9]{6}") && Integer.parseInt(index) < paper.chunkCount();
    }
}
