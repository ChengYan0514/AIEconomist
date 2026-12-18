package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobItemKey;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.BooleanSupplier;

import com.paperflow.vector.model.VectorRows.PaperSnapshot;
import java.util.stream.Collectors;

final class VectorCommit {
    record Outcome(UUID jobId, int sequence, String state, String message, Map<String, Object> result) {}
    private final VectorStore store;
    private final JobJson json;
    private final String collection;
    private final long graceSeconds;

    VectorCommit(VectorStore store, JobJson json, String collection, long graceSeconds) {
        this.store = store;
        this.json = json;
        this.collection = collection;
        this.graceSeconds = graceSeconds;
    }

    void complete(List<VectorPipeline.Work> batch, VectorConfig config, BooleanSupplier settingsCurrent) {
        String[] ids = batch.stream().map(work -> work.item.paperId()).toArray(String[]::new);
        store.lockPapers(ids);
        var items = batch.stream().map(work -> work.item).toList();
        var active = store.lockClaims(keys(json, items)).stream().map(VectorCommit::key).collect(Collectors.toSet());
        var live = store.snapshots(ids).stream().collect(Collectors.toMap(PaperSnapshot::paperId, Function.identity()));
        boolean settingsMatch = settingsCurrent.getAsBoolean();
        var failures = new ArrayList<Map<String, Object>>();
        var outcomes = new ArrayList<Outcome>();
        var publishable = new ArrayList<VectorPipeline.Work>();
        var discard = new ArrayList<JobItem>();
        for (var work : batch) {
            if (!work.wrote) discard.add(work.item);
            if (!active.contains(key(work.item))) continue;
            boolean current = samePaper(work.paper, live.get(work.item.paperId()));
            if (!current || !settingsMatch) {
                work.error = new VectorException("VECTOR_SNAPSHOT_CHANGED", "论文或向量服务配置已更新，可重新提交");
            }
            if (work.error != null) {
                if (current && settingsMatch && config.enabled() && work.paper.eligible()) failures.add(failure(work));
                outcomes.add(failed(work.item, work.error.code(), work.error.getMessage()));
            } else if (work.skipped) {
                outcomes.add(outcome(work.item, "SKIPPED", "已存在相同向量", Map.of("chunkCount", work.paper.chunkCount())));
            } else {
                publishable.add(work);
            }
        }
        if (!failures.isEmpty()) store.failures(collection, config.model(), rows(json, failures));
        publish(publishable, config, outcomes, discard);
        finish(outcomes);
        if (!discard.isEmpty()) store.forgetWrites(keys(json, discard));
        scheduleCleanup(batch, discard);
    }

    private void scheduleCleanup(List<VectorPipeline.Work> batch, List<JobItem> discard) {
        var done = new HashSet<>(discard);
        var orphaned = batch.stream().filter(work -> work.wrote && !done.contains(work.item))
                .collect(Collectors.partitioningBy(work -> work.ambiguousWrite));
        orphaned.forEach((ambiguous, work) -> {
            if (!work.isEmpty()) store.scheduleWrites(keys(json, work.stream().map(item -> item.item).toList()),
                    ambiguous ? graceSeconds : 0);
        });
    }

    private static boolean samePaper(PaperSnapshot before, PaperSnapshot now) {
        return before != null && now != null && before.eligible() == now.eligible()
                && now.version() == before.version() && now.vectorVersion() == before.vectorVersion()
                && now.snapshotHash().equals(before.snapshotHash());
    }

    private void publish(List<VectorPipeline.Work> batch, VectorConfig config, List<Outcome> outcomes,
                         List<JobItem> discard) {
        if (batch.isEmpty()) return;
        var data = batch.stream().map(VectorCommit::publication).toList();
        var published = new HashSet<>(store.publish(collection, config.model(), rows(json, data)));
        for (var work : batch) {
            if (published.contains(work.item.paperId())) {
                outcomes.add(outcome(work.item, "SUCCEEDED", "全文向量化已完成", Map.of("chunkCount", work.chunkCount)));
                discard.add(work.item);
            } else {
                outcomes.add(failed(work.item, "VECTOR_SNAPSHOT_CHANGED", "论文或向量状态已更新，可重新提交"));
            }
        }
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
                "prefix", work.prefix, "contentHash", work.contentHash, "chunkCount", work.chunkCount);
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
