package com.paperflow.causal.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalBatchStore.PublishedBlocks;
import com.paperflow.causal.model.CausalConflict;
import org.springframework.transaction.support.TransactionTemplate;
import com.paperflow.causal.extraction.CausalExtractionModels.*;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.causal.model.ReviewPolicy;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class CausalPublicationExecutor {
    private static final Logger LOG = LoggerFactory.getLogger(CausalPublicationExecutor.class);
    private final CausalBatchStore store;
    private final CausalFactWriter writer;
    private final CausalPayloadValidator validator;
    private final CausalReadModelRefresher readModel;
    private final CausalEventHub events;
    private final AuditLog audit;
    private final ObjectMapper json;

    private final TransactionTemplate transactions;

    public CausalPublicationExecutor(
            CausalBatchStore store, CausalFactWriter writer, CausalPayloadValidator validator,
            CausalReadModelRefresher readModel, CausalEventHub events, AuditLog audit, ObjectMapper json, TransactionTemplate transactions
    ) {
        this.store = store;
        this.writer = writer;
        this.validator = validator;
        this.readModel = readModel;
        this.events = events;
        this.audit = audit;
        this.json = json;
        this.transactions = transactions;
    }

    PublishedBlocks verifyBlocks(RunRow run) {
        if (!store.isPaperEligible(run.paperId(), run.workId(), run.sourceId())) {
            throw changed();
        }
        var blocks = store.loadPublishedBlocks(run.paperId());
        if (blocks.blocks().isEmpty()) throw new CausalConflict("NO_PUBLISHED_BLOCKS", "NO_PUBLISHED_BLOCKS: 缺少可用的已发布全文内容块");
        return blocks;
    }

    void holdForReview(UUID batchId, RunRow run, EngineRunStatus terminal, String actor) {
        if (terminal.resultJson() == null) throw new IllegalStateException("INVALID_RESULT: 引擎未返回结构化抽取结果");
        var validated = validator.parseAndValidate(run.workId(), terminal.resultJson());
        var editableClaims = validator.toEditableClaims(validated.rows());
        String draftPayloadJson = writeJson(editableClaims);
        String metricsJson = writeJson(validated.metrics());
        store.markPendingReview(run.runId(), draftPayloadJson, metricsJson);
        audit.record(actor, "CAUSAL_RUN_HELD_FOR_REVIEW", "CAUSAL_RUN", run.runId().toString(), AuditOutcome.SUCCEEDED,
                Map.of("batchId", batchId.toString(), "workId", run.workId(), "claims", validated.rows().size()));
        emit(batchId, run, RunStatus.PENDING_REVIEW, RunStage.PUBLISH, validated.metrics(), null);
    }

    String hashForRun(RunRow run, PublishedBlocks input) {
        String content = validator.inputHash(run.paperId(), run.workId(), run.sourceId(), input.blocks());
        String current = CausalPayloadValidator.digest("SHA-256", input.parseId() + ":" + content);
        if (run.inputHash() == null || current.equals(run.inputHash())) return current;
        if (content.equals(run.inputHash()) && !store.publishedAfterBatchStarted(run.runId())) return content;
        throw changed();
    }

    void publish(UUID batchId, RunRow run, String inputHash, EngineRunStatus terminal, String actor) {
        if (terminal.resultJson() == null) throw new IllegalStateException("INVALID_RESULT: 引擎未返回结构化抽取结果");
        var validated = validator.parseAndValidate(run.workId(), terminal.resultJson());
        commit(batchId, run, inputHash, validated, actor, false);
    }

    void publishValidatedClaims(RunRow run, CausalPayloadValidator.ValidatedResult validated, String actor) {
        if (run.inputHash() == null) throw changed();
        commit(run.batchId(), run, run.inputHash(), validated, actor, true);
    }

    private void commit(UUID batchId, RunRow run, String expected, CausalPayloadValidator.ValidatedResult validated,
                        String actor, boolean reviewed) {
        var previous = reviewed ? RunStatus.PENDING_REVIEW : RunStatus.RUNNING;
        String metrics = writeJson(validated.metrics());
        transactions.executeWithoutResult(status -> {
            lockInState(run, previous);
            store.markPublishing(run.runId(), metrics, validated.payloadHash(), actor);
        });
        try {
            transactions.executeWithoutResult(status -> {
                var latest = lockInState(run, RunStatus.PUBLISHING);
                if (!expected.equals(hashForRun(latest, verifyBlocks(latest)))) throw changed();
                emit(batchId, run, RunStatus.PUBLISHING, RunStage.PUBLISH, validated.metrics(), null);
                var outcome = writer.publishIdempotently(run.runId(), run.workId(), validated.payloadHash(), validated.rows());
                confirm(run, metrics, actor, reviewed, outcome.rowCount(), outcome.alreadyApplied());
            });
        } catch (RuntimeException failure) {
            releaseIfUncommitted(run, validated.payloadHash(), previous, failure);
            throw failure;
        }
        readModel.refreshAsync();
        emit(batchId, run, RunStatus.SUCCEEDED, RunStage.PUBLISH, validated.metrics(), null);
    }

    private RunRow lockInState(RunRow run, RunStatus status) {
        store.lockPublication(run.paperId(), run.runId());
        var latest = store.findRun(run.runId());
        if (latest == null || latest.status() != status) {
            throw new CausalConflict("RUN_STATE_CHANGED", "因果抽取状态已变化");
        }
        return latest;
    }

    private void releaseIfUncommitted(RunRow run, String hash, RunStatus previous, RuntimeException original) {
        try {
            transactions.executeWithoutResult(status -> {
                store.lockPublication(run.paperId(), run.runId());
                var receipt = writer.findReceipt(run.runId());
                if (receipt == null || !hash.equals(receipt.payloadHash()) || !run.workId().equals(receipt.workId())) {
                    store.releasePublication(run.runId(), previous);
                    store.finalizeBatchIfComplete(run.batchId());
                }
            });
        } catch (RuntimeException recoveryError) {
            original.addSuppressed(recoveryError);
        }
    }

    void reconcilePublications(boolean startup) {
        for (RunRow run : store.listPublishingRuns()) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(status -> reconcile(run, startup)))) {
                    readModel.refreshAsync();
                }
            } catch (RuntimeException error) {
                LOG.warn("Publication confirmation pending for run {}", run.runId(), error);
            }
        }
    }

    private boolean reconcile(RunRow run, boolean startup) {
        store.lockPublication(run.paperId(), run.runId());
        var latest = store.findRun(run.runId());
        if (latest == null || latest.status() != RunStatus.PUBLISHING) return false;
        var intent = store.publicationIntent(run.runId());
        var receipt = writer.findReceipt(run.runId());
        boolean reviewed = store.findBatch(run.batchId()).reviewPolicy() == ReviewPolicy.MANUAL_REVIEW;
        if (receipt != null) {
            if (intent.payloadHash() != null) receipt.verify(run.workId(), intent.payloadHash());
            confirm(latest, latest.metricsJson(), Objects.requireNonNullElse(intent.actor(), "system"),
                    reviewed, receipt.rowCount(), true);
            return true;
        }
        if (startup || intent.expired()) {
            store.releasePublication(run.runId(), reviewed ? RunStatus.PENDING_REVIEW : RunStatus.RUNNING);
            if (!reviewed) {
                store.markFailed(run.runId(), "INTERRUPTED", "服务重启导致运行中断，可重试继续", latest.metricsJson());
            }
            store.finalizeBatchIfComplete(run.batchId());
        }
        return false;
    }

    private void confirm(RunRow run, String metrics, String actor, boolean reviewed, int count, boolean replay) {
        store.lockBatch(run.batchId());
        store.markSucceeded(run.runId(), metrics);
        store.finalizeBatchIfComplete(run.batchId());
        audit.record(actor, reviewed ? "CAUSAL_RUN_PUBLISHED_FROM_REVIEW" : "CAUSAL_RUN_PUBLISHED",
                "CAUSAL_RUN", run.runId().toString(), AuditOutcome.SUCCEEDED,
                Map.of("batchId", run.batchId().toString(), "workId", run.workId(),
                        "claims", count, "alreadyApplied", replay));
    }

    private static CausalConflict changed() {
        return new CausalConflict("INPUT_CHANGED", "INPUT_CHANGED: 发布前检测到全文或关联已变化");
    }

    void emit(UUID batchId, RunRow run, RunStatus status, RunStage stage, RunMetrics metrics, String code) {
        var view = store.findBatchView(batchId);
        events.publish(new RunEvent(batchId, run.runId(), run.paperId(), run.workId(), status.name(), stage.name(),
                metrics == null ? RunMetrics.empty() : metrics, code, view == null ? "RUNNING" : view.status(), Instant.now()));
    }

    String writeJson(Object value) {
        try { return json.writeValueAsString(value == null ? RunMetrics.empty() : value); }
        catch (Exception error) { return "{}"; }
    }
}
