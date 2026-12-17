package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobItemKey;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

final class VectorCommit {
    record Outcome(UUID jobId, int sequence, String state, String message, Map<String, Object> result) {}
    private final VectorStore store;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final String collection;

    VectorCommit(VectorStore store, JobJson json, TransactionTemplate transactions, String collection) {
        this.store = store;
        this.json = json;
        this.transactions = transactions;
        this.collection = collection;
    }

    void complete(List<VectorPipeline.Work> batch, VectorConfig config, boolean settingsCurrent) {
        transactions.executeWithoutResult(status -> completeLocked(batch, config, settingsCurrent));
    }

    private void completeLocked(List<VectorPipeline.Work> batch, VectorConfig config, boolean settingsCurrent) {
        String[] ids = batch.stream().map(work -> work.item.paperId()).toArray(String[]::new);
        store.lockPapers(ids);
        var items = batch.stream().map(work -> work.item).toList();
        var active = store.lockClaims(keys(json, items)).stream().map(VectorCommit::key).collect(Collectors.toSet());
        var live = store.snapshots(ids).stream().collect(Collectors.toMap(paper -> paper.paperId(), Function.identity()));
        var publish = new ArrayList<Map<String, Object>>();
        var failures = new ArrayList<Map<String, Object>>();
        var outcomes = new ArrayList<Outcome>();
        var publishable = new ArrayList<VectorPipeline.Work>();
        for (var work : batch) {
            boolean valid = active.contains(key(work.item));
            var snapshot = live.get(work.item.paperId());
            if (!valid) {
                queueCleanup(work);
                continue;
            }
            boolean current = work.paper != null && snapshot != null && snapshot.version() == work.paper.version()
                    && snapshot.vectorVersion() == work.paper.vectorVersion() && snapshot.snapshotHash().equals(work.paper.snapshotHash());
            if (!current || !settingsCurrent) {
                work.error = new VectorException("VECTOR_SNAPSHOT_CHANGED", "论文或向量服务配置已更新，可重新提交");
            }
            if (work.error != null) {
                if (current && settingsCurrent && config.enabled()) failures.add(failure(work));
                outcomes.add(failed(work.item, work.error.code(), work.error.getMessage()));
                queueCleanup(work);
            } else if (work.skipped) {
                outcomes.add(outcome(work.item, "SKIPPED", "已存在相同向量", Map.of("chunkCount", work.paper.chunkCount())));
            } else {
                publish.add(publication(work));
                publishable.add(work);
            }
        }
        if (!failures.isEmpty()) store.failures(collection, config.model(), rows(json, failures));
        publish(publishable, publish, config, outcomes);
        finish(outcomes);
    }

    private void publish(List<VectorPipeline.Work> batch, List<Map<String, Object>> rows, VectorConfig config,
                         List<Outcome> outcomes) {
        if (rows.isEmpty()) return;
        var published = new HashSet<>(store.publish(collection, config.model(), rows(json, rows)));
        for (var work : batch) {
            if (published.contains(work.item.paperId())) {
                outcomes.add(outcome(work.item, "SUCCEEDED", "全文向量化已完成", Map.of("chunkCount", work.chunks.chunks().size())));
            } else {
                outcomes.add(failed(work.item, "VECTOR_SNAPSHOT_CHANGED", "论文或向量状态已更新，可重新提交"));
                queueCleanup(work);
            }
        }
    }

    private void queueCleanup(VectorPipeline.Work work) {
        if (work.wrote) store.addCleanup(work.item.paperId(), collection, work.prefix, work.paper.snapshotHash());
    }

    void finish(List<Outcome> outcomes) {
        if (outcomes.isEmpty()) return;
        var rows = rows(json, outcomes);
        if (store.finish(rows) != outcomes.size()) throw new IllegalStateException("向量任务终态写入不完整");
        audit(outcomes);
    }

    void audit(List<Outcome> outcomes) {
        var written = store.auditFinished(rows(json, outcomes));
        var expected = outcomes.stream().map(outcome -> new JobItemKey(outcome.jobId(), outcome.sequence())).collect(Collectors.toSet());
        if (written.size() != outcomes.size() || !expected.equals(new HashSet<>(written))) {
            throw new IllegalStateException("向量任务逐项审计写入不完整");
        }
    }

    static String[] keys(JobJson json, List<JobItem> items) {
        return rows(json, items.stream().map(item -> Map.of("jobId", item.jobId(), "sequence", item.sequence())).toList());
    }

    static String[] rows(JobJson json, List<?> records) {
        return records.stream().map(json::write).toArray(String[]::new);
    }

    private static String key(JobItem item) { return key(item.jobId(), item.sequence()); }
    private static String key(UUID id, int sequence) { return id + ":" + sequence; }

    private static Map<String, Object> publication(VectorPipeline.Work work) {
        return Map.of("paperId", work.paper.paperId(), "vectorVersion", work.paper.vectorVersion(),
                "snapshotHash", work.paper.snapshotHash(), "version", work.paper.version(),
                "prefix", work.prefix, "contentHash", work.chunks.contentHash(), "chunkCount", work.chunks.chunks().size());
    }

    private static Map<String, Object> failure(VectorPipeline.Work work) {
        return Map.of("paperId", work.paper.paperId(), "vectorVersion", work.paper.vectorVersion(),
                "snapshotHash", work.paper.snapshotHash(), "message", work.error.getMessage());
    }

    static Outcome failed(JobItem item, String code, String message) {
        return outcome(item, "FAILED", message, Map.of("code", code));
    }

    static Outcome outcome(JobItem item, String state, String message, Map<String, Object> result) {
        return new Outcome(item.jobId(), item.sequence(), state, message, result);
    }
}
