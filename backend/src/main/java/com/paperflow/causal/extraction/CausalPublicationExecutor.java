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
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class CausalPublicationExecutor {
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
        String metricsJson = writeJson(validated.metrics());
        transactions.executeWithoutResult(status -> {
            store.lockPublication(run.paperId(), run.runId());
            var latest = store.findRun(run.runId());
            var expectedState = reviewed ? RunStatus.PENDING_REVIEW : RunStatus.RUNNING;
            if (latest == null || latest.status() != expectedState) {
                throw new CausalConflict("RUN_STATE_CHANGED", "因果抽取状态已变化");
            }
            if (!expected.equals(hashForRun(latest, verifyBlocks(latest)))) throw changed();
            writer.checkNoLegacyDuplicates(run.workId(), validated.rows());
            store.markPublishing(run.runId(), metricsJson);
            emit(batchId, run, RunStatus.PUBLISHING, RunStage.PUBLISH, validated.metrics(), null);
            var outcome = writer.publishIdempotently(run.runId(), run.workId(), validated.payloadHash(), validated.rows());
            store.markSucceeded(run.runId(), metricsJson);
            audit.record(actor, reviewed ? "CAUSAL_RUN_PUBLISHED_FROM_REVIEW" : "CAUSAL_RUN_PUBLISHED",
                    "CAUSAL_RUN", run.runId().toString(), AuditOutcome.SUCCEEDED,
                    Map.of("batchId", batchId.toString(), "workId", run.workId(),
                            "claims", outcome.rowCount(), "alreadyApplied", outcome.alreadyApplied()));
        });
        store.finalizeBatchIfComplete(batchId);
        emit(batchId, run, RunStatus.SUCCEEDED, RunStage.PUBLISH, validated.metrics(), null);
        readModel.refreshAsync();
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
