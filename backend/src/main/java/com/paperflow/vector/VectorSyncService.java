package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobStore;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.vector.VectorIndex.LegacyChunk;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.LegacyClaim;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public final class VectorSyncService implements AutoCloseable {
    private static final int PAGE_SIZE = 2000;
    private static final int QUERY_LIMIT = 16384;
    private static final String VERSION = ":v3:";
    private final VectorStore store;
    private final JobStore jobs;
    private final JobJson json;
    private final VectorIndex index;
    private final VectorOptions options;
    private final TransactionTemplate transactions;
    private final ServiceSettingsService settings;
    private final ExecutorService scans;

    public VectorSyncService(VectorStore store, JobStore jobs, JobJson json, VectorIndex index, VectorOptions options,
                             TransactionTemplate transactions, ServiceSettingsService settings) {
        this.store = store;
        this.jobs = jobs;
        this.json = json;
        this.index = index;
        this.options = options;
        this.transactions = transactions;
        this.settings = settings;
        scans = Executors.newFixedThreadPool(options.syncConcurrency());
    }

    Map<String, Object> run(JobItem item) {
        requireActive(item);
        boolean indexed = index.hasWorkIndex();
        var progress = new Progress();
        String after = null;
        for (;;) {
            requireActive(item);
            var page = store.syncCandidates(after, PAGE_SIZE);
            if (page.isEmpty()) return progress.result();
            var keys = page.stream().flatMap(paper -> LegacyVectorMatch.keys(paper).stream()).distinct().toList();
            var groups = read(keys, indexed);
            var owners = owners(groups.keySet());
            var claims = new ArrayList<LegacyClaim>();
            for (var paper : page) {
                progress.scanned++;
                var match = LegacyVectorMatch.resolve(paper, groups, owners);
                switch (match.kind()) {
                    case CLAIM -> claims.add(match.claim());
                    case MISSING -> progress.missing++;
                    case CONFLICT -> progress.conflicting++;
                    case INCOMPLETE -> progress.incomplete++;
                }
            }
            checkpoint(item, claims, progress);
            after = page.get(page.size() - 1).paperId();
        }
    }

    private void checkpoint(JobItem item, List<LegacyClaim> claims, Progress progress) {
        transactions.executeWithoutResult(status -> {
            if (!claims.isEmpty()) store.lockPapers(claims.stream().map(LegacyClaim::paperId).toArray(String[]::new));
            requireActive(item);
            if (!claims.isEmpty()) {
                int claimed = store.claimLegacy(options.collection(), VectorCommit.rows(json, claims));
                progress.claimed += claimed;
                progress.conflicting += claims.size() - claimed;
            }
            if (jobs.checkpoint(item.jobId(), item.sequence(), json.write(progress.result())) != 1) throw expired();
        });
    }

    private void requireActive(JobItem item) {
        if (!settings.current().vector().enabled() || !item.paperId().equals("__SYNC__:" + options.collection())) {
            throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭或对账集合已变更");
        }
        if (!jobs.claimActive(item.jobId(), item.sequence())) throw expired();
    }

    private static VectorException expired() {
        return new VectorException("CLAIM_EXPIRED", "对账任务执行时间已到期");
    }

    private Map<String, List<LegacyChunk>> read(List<String> keys, boolean indexed) {
        int batch = options.syncBatchSize();
        var pending = new ArrayList<CompletableFuture<List<LegacyChunk>>>();
        for (int start = 0; start < keys.size(); start += batch) {
            var group = keys.subList(start, Math.min(start + batch, keys.size()));
            pending.add(CompletableFuture.supplyAsync(() -> indexed ? byWork(group) : byPrimaryKey(group), scans));
        }
        return pending.stream().flatMap(result -> result.join().stream()).filter(LegacyVectorMatch::legacyId)
                .collect(Collectors.groupingBy(LegacyChunk::workId));
    }

    private List<LegacyChunk> byWork(List<String> keys) {
        var rows = index.byWork(keys, QUERY_LIMIT);
        if (rows.size() < QUERY_LIMIT) return rows;
        if (keys.size() == 1) return prefixes(List.of(keys.get(0) + VERSION));
        int middle = keys.size() / 2;
        var split = new ArrayList<>(byWork(keys.subList(0, middle)));
        split.addAll(byWork(keys.subList(middle, keys.size())));
        return split;
    }

    private List<LegacyChunk> byPrimaryKey(List<String> keys) {
        var first = index.byId(keys.stream().map(key -> key + VERSION + "000000").toList());
        var found = first.stream().filter(LegacyVectorMatch::legacyId).map(row -> row.workId() + VERSION).distinct().toList();
        return found.isEmpty() ? List.of() : prefixes(found);
    }

    private List<LegacyChunk> prefixes(List<String> prefixes) {
        var rows = index.byPrefix(prefixes, QUERY_LIMIT, null);
        if (rows.size() < QUERY_LIMIT) return rows;
        var split = new ArrayList<LegacyChunk>();
        if (prefixes.size() > 1) {
            int middle = prefixes.size() / 2;
            split.addAll(prefixes(prefixes.subList(0, middle)));
            split.addAll(prefixes(prefixes.subList(middle, prefixes.size())));
        } else {
            String prefix = prefixes.get(0);
            if (prefix.length() - prefix.lastIndexOf(':') > 6) {
                throw new VectorException("LEGACY_SCAN_LIMIT", "历史切片扫描达到集合返回上限");
            }
            for (int digit = 0; digit < 10; digit++) split.addAll(prefixes(List.of(prefix + digit)));
        }
        return split;
    }

    private Map<String, Set<String>> owners(Set<String> keys) {
        var result = new HashMap<String, Set<String>>();
        if (keys.isEmpty()) return result;
        for (var paper : store.keyOwners(keys.toArray(String[]::new))) {
            result.computeIfAbsent(paper.paperId(), ignored -> new HashSet<>()).add(paper.paperId());
            if (paper.matchedWorkId() != null) {
                result.computeIfAbsent(paper.matchedWorkId(), ignored -> new HashSet<>()).add(paper.paperId());
            }
        }
        return result;
    }

    private static final class Progress {
        final long start = System.nanoTime();
        int scanned, claimed, missing, conflicting, incomplete;
        Map<String, Object> result() {
            return Map.of("scanned", scanned, "claimed", claimed, "missing", missing, "conflicting", conflicting,
                    "incomplete", incomplete, "elapsedMs", (System.nanoTime() - start) / 1_000_000);
        }
    }

    @Override public void close() { scans.shutdownNow(); }
}
