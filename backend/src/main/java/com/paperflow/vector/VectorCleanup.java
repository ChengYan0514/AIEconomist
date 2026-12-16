package com.paperflow.vector;

import com.paperflow.job.JobItem;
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
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VectorCleanup implements AutoCloseable {
    private record Target(String paperId, String key, String prefix, String token) {}
    private static final Logger LOG = LoggerFactory.getLogger(VectorCleanup.class);
    private final VectorStore store;
    private final VectorIndex index;
    private final JobJson json;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean requested = new AtomicBoolean();

    public VectorCleanup(VectorStore store, VectorIndex index, JobJson json) {
        this.store = store;
        this.index = index;
        this.json = json;
    }

    void recover(JobItem item, String snapshotHash) {
        var data = json.tree(item.result());
        if (data == null || !data.hasNonNull("pendingPrefix") || !data.hasNonNull("collectionName")) return;
        String prefix = data.path("pendingPrefix").asText();
        String collection = data.path("collectionName").asText();
        if (prefix.startsWith(item.paperId() + ":v3:") && prefix.substring(item.paperId().length()).matches(":v3:[0-9a-f]{8}:")
                && collection.matches("[A-Za-z_][A-Za-z_0-9]{0,127}") && item.paperId().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 64) {
            store.addCleanup(item.paperId(), collection, prefix, snapshotHash);
        }
    }

    public void request() {
        requested.set(true);
        dispatch();
    }

    private void dispatch() {
        if (!running.compareAndSet(false, true) || executor.isShutdown()) return;
        executor.submit(() -> {
            try {
                while (requested.getAndSet(false)) clean(store.cleanupBatch(null));
            } catch (RuntimeException error) {
                LOG.warn("Vector cleanup will retry", error);
            } finally {
                running.set(false);
                if (requested.get()) dispatch();
            }
        });
    }

    private void clean(List<CleanupRow> rows) {
        var grouped = new HashMap<String, List<Target>>();
        for (CleanupRow row : rows) {
            json.tree(row.targets()).fields().forEachRemaining(entry -> {
                String key = entry.getKey();
                int split = key.indexOf(':');
                grouped.computeIfAbsent(key.substring(0, split), ignored -> new ArrayList<>())
                        .add(new Target(row.paperId(), key, key.substring(split + 1), entry.getValue().asText()));
            });
        }
        grouped.forEach((collection, targets) -> {
            for (int start = 0; start < targets.size(); start += 100) {
                delete(collection, targets.subList(start, Math.min(start + 100, targets.size())));
            }
        });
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
