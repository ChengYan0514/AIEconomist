package com.paperflow.causal.extraction;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalBatchStore.PublicationIntent;
import com.paperflow.causal.model.CausalConflict;
import org.springframework.transaction.support.TransactionTemplate;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.causal.model.ReviewPolicy;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;

public final class CausalPublicationExecutor {
    private static final Logger LOG = LoggerFactory.getLogger(CausalPublicationExecutor.class);
    private final CausalBatchStore store;
    private final CausalFactWriter writer;
    private final CausalPayloadValidator validator;
    private final CausalReadModelRefresher readModel;
    private final CausalRunEvents events;
    private final AuditLog audit;
    private final CausalRunJson json;

    private final TransactionTemplate transactions;

    public CausalPublicationExecutor(
            CausalBatchStore store, CausalFactWriter writer, CausalPayloadValidator validator,
            CausalReadModelRefresher readModel, CausalRunEvents events, AuditLog audit, CausalRunJson json, TransactionTemplate transactions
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

    void publish(RunRow run, String inputHash, CausalPayloadValidator.ValidatedResult validated, String actor) {
        commit(run, inputHash, validated, actor, false);
    }

    void publishValidatedClaims(RunRow run, CausalPayloadValidator.ValidatedResult validated, String actor) {
        if (run.inputHash() == null) throw CausalPublicationInput.changed();
        commit(run, run.inputHash(), validated, actor, true);
    }

    private void commit(RunRow run, String expected, CausalPayloadValidator.ValidatedResult validated,
                        String actor, boolean reviewed) {
        var previous = reviewed ? RunStatus.PENDING_REVIEW : RunStatus.RUNNING;
        String metrics = json.write(validated.metrics());
        var attempt = transactions.execute(status -> {
            lockInState(run, previous);
            store.markPublishing(run.runId(), metrics, validated.payloadHash(), actor);
            return store.publicationIntent(run.runId());
        });
        events.emit(run, RunStatus.PUBLISHING, RunStage.PUBLISH, validated.metrics(), null);
        try {
            transactions.executeWithoutResult(status -> {
                var latest = lockInState(run, RunStatus.PUBLISHING);
                if (!attempt.sameAttempt(store.publicationIntent(run.runId()))) {
                    throw new CausalConflict("RUN_STATE_CHANGED", "因果发布请求已变化");
                }
                CausalPublicationInput.load(store, validator, latest).verify(expected);
                var outcome = writer.publishIdempotently(run.runId(), run.workId(), validated.payloadHash(), validated.rows());
                confirm(run, metrics, actor, reviewed, outcome.rowCount(), outcome.alreadyApplied());
            });
        } catch (RuntimeException failure) {
            releaseIfUncommitted(run, attempt, previous, failure);
            throw failure;
        }
        readModel.refreshAsync();
        events.emit(run, RunStatus.SUCCEEDED, RunStage.PUBLISH, validated.metrics(), null);
    }

    private RunRow lockInState(RunRow run, RunStatus status) {
        store.lockPublication(run.paperId(), run.runId());
        var latest = store.findRun(run.runId());
        if (latest == null || latest.status() != status) {
            throw new CausalConflict("RUN_STATE_CHANGED", "因果抽取状态已变化");
        }
        return latest;
    }

    private void releaseIfUncommitted(RunRow run, PublicationIntent attempt, RunStatus previous, RuntimeException original) {
        try {
            transactions.executeWithoutResult(status -> {
                store.lockPublication(run.paperId(), run.runId());
                if (!attempt.sameAttempt(store.publicationIntent(run.runId()))) return;
                var receipt = writer.findReceipt(run.runId());
                if (receipt == null || !attempt.payloadHash().equals(receipt.payloadHash()) || !run.workId().equals(receipt.workId())) {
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
                    events.emit(run, RunStatus.SUCCEEDED, RunStage.PUBLISH, json.metrics(run.metricsJson()), null);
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
}
