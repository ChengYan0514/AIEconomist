package com.paperflow.causal.extraction;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalExtractionModels.RunMetrics;
import com.paperflow.causal.extraction.CausalPayloadValidator.ValidatedResult;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Objects;

public final class CausalRunUpdates {
    private final CausalBatchStore store;
    private final CausalRunEvents events;
    private final CausalPayloadValidator validator;
    private final CausalRunJson json;
    private final AuditLog audit;
    private final TransactionTemplate transactions;

    public CausalRunUpdates(CausalBatchStore store, CausalRunEvents events, CausalPayloadValidator validator,
                            CausalRunJson json, AuditLog audit, TransactionTemplate transactions) {
        this.store = store;
        this.events = events;
        this.validator = validator;
        this.json = json;
        this.audit = audit;
        this.transactions = transactions;
    }

    boolean start(RunRow run, String hash, String engineId) {
        if (!store.markRunning(run.runId(), hash, engineId, RunStage.PREPARE)) return false;
        events.emit(run, RunStatus.RUNNING, RunStage.PREPARE, RunMetrics.empty(), null);
        return true;
    }

    void progress(RunRow run, RunStage stage, RunMetrics metrics) {
        if (store.updateProgress(run.runId(), stage, json.write(metrics))) {
            events.emit(run, RunStatus.RUNNING, stage, metrics, null);
        }
    }

    void holdForReview(RunRow run, ValidatedResult result, String actor) {
        String draft = json.write(validator.toEditableClaims(result.rows()));
        String metrics = json.write(result.metrics());
        boolean changed = Boolean.TRUE.equals(transactions.execute(status -> {
            if (!store.markPendingReview(run.runId(), draft, metrics)) return false;
            audit.record(actor, "CAUSAL_RUN_HELD_FOR_REVIEW", "CAUSAL_RUN", run.runId().toString(), AuditOutcome.SUCCEEDED,
                    Map.of("batchId", run.batchId().toString(), "workId", run.workId(), "claims", result.rows().size()));
            return true;
        }));
        if (changed) events.emit(run, RunStatus.PENDING_REVIEW, RunStage.PUBLISH, result.metrics(), null);
    }

    void cancel(RunRow run) {
        if (store.markCancelled(run.runId())) {
            events.emit(run, RunStatus.CANCELLED, run.stage(), RunMetrics.empty(), "CANCELLED");
        }
    }

    void fail(RunRow run, String actor, String code, String message) {
        boolean changed = Boolean.TRUE.equals(transactions.execute(status -> {
            if (!store.markFailed(run.runId(), code, message, run.metricsJson())) return false;
            audit.record(actor, "CAUSAL_RUN_FAILED", "CAUSAL_RUN", run.runId().toString(), AuditOutcome.FAILED,
                    Map.of("batchId", run.batchId().toString(), "workId", Objects.toString(run.workId(), ""), "code", code));
            return true;
        }));
        if (changed) events.emit(run, RunStatus.FAILED, run.stage(), RunMetrics.empty(), code);
    }
}
