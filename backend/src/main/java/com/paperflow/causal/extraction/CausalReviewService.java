package com.paperflow.causal.extraction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalExtractionModels.*;
import com.paperflow.causal.model.CausalConflict;
import com.paperflow.causal.model.CausalNotFound;
import com.paperflow.causal.model.RunStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class CausalReviewService {
    private final CausalBatchStore store;
    private final CausalPublicationExecutor publisher;
    private final CausalPayloadValidator validator;
    private final TransactionTemplate transactions;
    private final AuditLog audit;
    private final ObjectMapper json;

    public CausalReviewService(CausalBatchStore store, CausalPublicationExecutor publisher, CausalPayloadValidator validator,
                               TransactionTemplate transactions, AuditLog audit, ObjectMapper json) {
        this.store = store;
        this.publisher = publisher;
        this.validator = validator;
        this.transactions = transactions;
        this.audit = audit;
        this.json = json;
    }

    public List<RunReviewDraft> getBatchReviewDrafts(UUID batchId) {
        if (store.findBatchView(batchId) == null) throw new CausalNotFound("CAUSAL_BATCH_NOT_FOUND", "因果抽取批次不存在");
        return store.listPendingReviewDrafts(batchId);
    }

    public RunReviewDraft getRunReviewDraft(UUID runId) {
        RunReviewDraft draft = store.getRunReviewDraft(runId);
        if (draft == null) throw new CausalNotFound("CAUSAL_RUN_NOT_FOUND", "待审核记录不存在");
        return draft;
    }

    public void dismissRunReview(String actor, UUID runId) {
        RunRow run = requireRun(runId);
        if (run.status() != RunStatus.PENDING_REVIEW) {
            throw new CausalConflict("RUN_NOT_PENDING_REVIEW", "当前记录不处于待审核状态");
        }
        transactions.executeWithoutResult(s -> {
            store.lockPublication(run.paperId(), runId);
            if (requireRun(runId).status() != RunStatus.PENDING_REVIEW) {
                throw new CausalConflict("RUN_NOT_PENDING_REVIEW", "当前记录不处于待审核状态");
            }
            store.dismissReview(runId);
            audit.record(actor, "CAUSAL_RUN_REVIEW_DISMISSED", "CAUSAL_RUN", runId.toString(), AuditOutcome.SUCCEEDED,
                    Map.of("batchId", run.batchId().toString(), "workId", run.workId()));
        });
        store.finalizeBatchIfComplete(run.batchId());
        publisher.emit(run.batchId(), run, RunStatus.CANCELLED, run.stage(), RunMetrics.empty(), "CANCELLED");
    }

    public void submitRunReview(String actor, UUID runId, List<EditableClaimItem> claims) {
        RunRow run = requireRun(runId);
        if (run.status() != RunStatus.PENDING_REVIEW) {
            throw new CausalConflict("RUN_NOT_PENDING_REVIEW", "当前记录不处于待审核状态");
        }
        RunMetrics originalMetrics = parseMetrics(run.metricsJson());
        var validated = validator.parseAndValidateEditedClaims(run.workId(), claims, originalMetrics);
        publisher.publishValidatedClaims(run, validated, actor);
    }

    public void submitBatchReview(String actor, UUID batchId, List<RunReviewDraft> drafts) {
        if (store.findBatchView(batchId) == null) throw new CausalNotFound("CAUSAL_BATCH_NOT_FOUND", "因果抽取批次不存在");
        if (drafts == null) return;
        for (RunReviewDraft item : drafts) {
            if (item.runId() != null) submitRunReview(actor, item.runId(), item.claims());
        }
    }

    private RunMetrics parseMetrics(String jsonStr) {
        try { return jsonStr == null ? RunMetrics.empty() : json.readValue(jsonStr, RunMetrics.class); }
        catch (Exception e) { return RunMetrics.empty(); }
    }

    private RunRow requireRun(UUID runId) {
        RunRow row = store.findRun(runId);
        if (row == null) throw new CausalNotFound("CAUSAL_RUN_NOT_FOUND", "单篇抽取记录不存在");
        return row;
    }
}
