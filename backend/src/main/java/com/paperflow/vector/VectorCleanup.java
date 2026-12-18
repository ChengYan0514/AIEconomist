package com.paperflow.vector;

import com.paperflow.job.JobItemKey;
import com.paperflow.vector.model.VectorRows.WriteAttempt;
import org.springframework.transaction.support.TransactionTemplate;
import com.paperflow.job.JobJson;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorRows.CleanupRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.stream.Collectors;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VectorCleanup implements AutoCloseable {
    private record Target(String paperId, String key, String prefix, String token) {}
    private static final Logger LOG = LoggerFactory.getLogger(VectorCleanup.class);
    private final VectorStore store;
    private final VectorIndex index;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final long graceSeconds;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean requested = new AtomicBoolean();

    public VectorCleanup(VectorStore store, VectorIndex index, JobJson json, TransactionTemplate transactions, long graceSeconds) {
        this.store = store;
        this.index = index;
        this.json = json;
        this.transactions = transactions;
        this.graceSeconds = graceSeconds;
    }

    public void request() {
        requested.set(true);
        dispatch();
    }

    private void dispatch() {
        if (!running.compareAndSet(false, true) || executor.isShutdown()) return;
        executor.submit(() -> {
            try {
                while (requested.getAndSet(false)) {
                    while (Boolean.TRUE.equals(transactions.execute(status -> cleanAbandoned()))) {
                        // Continue while a full page of attempts was processed.
                    }
                    clean(store.cleanupBatch(null));
                }
            } catch (RuntimeException error) {
                LOG.warn("Vector cleanup will retry", error);
            } finally {
                running.set(false);
                if (requested.get()) dispatch();
            }
        });
    }

    private boolean cleanAbandoned() {
        var attempts = store.abandonedWrites(graceSeconds);
        var published = attempts.stream().filter(WriteAttempt::published).toList();
        if (!published.isEmpty()) store.forgetWrites(keys(published));
        var pending = attempts.stream().filter(attempt -> !attempt.published())
                .collect(Collectors.groupingBy(WriteAttempt::collectionName));
        pending.forEach((collection, group) -> {
            try {
                index.delete(collection, group.stream().map(WriteAttempt::chunkPrefix).toList());
                store.forgetWrites(keys(group));
            } catch (VectorException error) {
                store.scheduleWrites(keys(group), 60);
                LOG.warn("Unpublished vector cleanup will retry for collection {} ({})", collection, error.code());
            }
        });
        return attempts.size() == 100;
    }

    private String[] keys(List<WriteAttempt> attempts) {
        return VectorCommit.rows(json, attempts.stream().map(row -> new JobItemKey(row.jobId(), row.sequence())).toList());
    }

    private void clean(List<CleanupRow> rows) {
        var grouped = new HashMap<String, List<Target>>();
        for (CleanupRow row : rows) {
            json.tree(row.targets()).fields().forEachRemaining(entry -> {
                String key = entry.getKey();
                int split = key.indexOf(':');
                String prefix = key.substring(split + 1);
                if (key.equals(row.activeKey()) || split < 1 || !platformPrefix(row.paperId(), prefix)) {
                    store.acknowledgeCleanup(row.paperId(), json.write(Map.of(key, entry.getValue().asText())));
                } else {
                    grouped.computeIfAbsent(key.substring(0, split), ignored -> new ArrayList<>())
                            .add(new Target(row.paperId(), key, prefix, entry.getValue().asText()));
                }
            });
        }
        grouped.forEach((collection, targets) -> {
            for (int start = 0; start < targets.size(); start += 100) {
                delete(collection, targets.subList(start, Math.min(start + 100, targets.size())));
            }
        });
    }

    private static boolean platformPrefix(String paper, String prefix) {
        return prefix.startsWith(paper) && prefix.substring(paper.length()).matches(":v3:[0-9a-f]{8}:");
    }

    private void delete(String collection, List<Target> targets) {
        try {
            index.delete(collection, targets.stream().map(Target::prefix).distinct().toList());
        } catch (VectorException error) {
            LOG.warn("Milvus vector cleanup will retry for collection {} ({})", collection, error.code());
            return;
        }
        Map<String, Map<String, String>> completed = new HashMap<>();
        targets.forEach(target -> completed.computeIfAbsent(target.paperId(), ignored -> new HashMap<>())
                .put(target.key(), target.token()));
        completed.forEach((id, done) -> store.acknowledgeCleanup(id, json.write(done)));
    }

    @Override public void close() {
        executor.shutdownNow();
    }
}
