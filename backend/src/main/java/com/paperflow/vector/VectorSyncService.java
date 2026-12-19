package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobStore;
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
import java.util.function.BooleanSupplier;

public final class VectorSyncService implements AutoCloseable {
    private static final int PAGE_SIZE = 2000;
    private final VectorStore store;
    private final JobStore jobs;
    private final JobJson json;
    private final LegacyVectorScan scan;
    private final VectorOptions options;
    private final TransactionTemplate transactions;
    private final BooleanSupplier enabled;

    public VectorSyncService(VectorStore store, JobStore jobs, JobJson json, VectorIndex index, VectorOptions options,
                             TransactionTemplate transactions, BooleanSupplier enabled) {
        this.store = store;
        this.jobs = jobs;
        this.json = json;
        this.scan = new LegacyVectorScan(index, options);
        this.options = options;
        this.transactions = transactions;
        this.enabled = enabled;
    }

    Map<String, Object> run(JobItem item) {
        requireActive(item);
        boolean indexed = scan.hasWorkIndex();
        var progress = new Progress();
        String after = null;
        for (;;) {
            requireActive(item);
            var page = store.syncCandidates(after, PAGE_SIZE);
            if (page.isEmpty()) return progress.result();
            var keys = page.stream().flatMap(paper -> LegacyVectorMatch.keys(paper).stream()).distinct().toList();
            var groups = scan.read(keys, indexed);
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
                int claimed = store.claimLegacy(options.collection(), json.rows(claims));
                progress.claimed += claimed;
                progress.conflicting += claims.size() - claimed;
            }
            if (jobs.checkpoint(item.jobId(), item.sequence(), json.write(progress.result())) != 1) throw expired();
        });
    }

    private void requireActive(JobItem item) {
        if (!enabled.getAsBoolean() || !item.paperId().equals("__SYNC__:" + options.collection())) {
            throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭或对账集合已变更");
        }
        if (!jobs.claimActive(item.jobId(), item.sequence())) throw expired();
    }

    private static VectorException expired() {
        return new VectorException("CLAIM_EXPIRED", "对账任务执行时间已到期");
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

    @Override public void close() { scan.close(); }
}
