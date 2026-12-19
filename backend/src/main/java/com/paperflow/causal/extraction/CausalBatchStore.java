package com.paperflow.causal.extraction;

import com.paperflow.causal.extraction.CausalExtractionModels.*;
import com.paperflow.causal.model.IngestionMode;
import com.paperflow.causal.model.ReviewPolicy;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface CausalBatchStore {
    record BatchRow(UUID batchId, IngestionMode mode, ReviewPolicy reviewPolicy, String scopeJson, String configJson, boolean cancelled) {}

    record RunRow(
            UUID runId, UUID batchId, String paperId, String workId, String sourceId,
            String inputHash, String engineRunId, RunStatus status, RunStage stage, String metricsJson, String draftPayloadJson
    ) {}

    List<TargetCandidate> resolveTargets(TargetSpec target, int limitPlusOne);
    record PublishedBlocks(UUID parseId, List<BlockExportRow> blocks) {}
    PublishedBlocks loadPublishedBlocks(String paperId);
    void lockPublication(String paperId, UUID runId);
    void lockBatch(UUID batchId);
    boolean publishedAfterBatchStarted(UUID runId);
    boolean isPaperEligible(String paperId, String expectedWorkId, String expectedSourceId);
    void createBatch(UUID batchId, IngestionMode mode, ReviewPolicy reviewPolicy, String scopeJson, String configJson, List<RunRow> runs);
    BatchRow findBatch(UUID batchId);
    CausalBatchView findBatchView(UUID batchId);
    List<CausalBatchView> listBatchViews(int offset, int size);
    long countBatches();
    List<CausalRunView> listRunViews(UUID batchId, String statusFilter, int offset, int size);
    long countRunViews(UUID batchId, String statusFilter);
    RunRow findRun(UUID runId);
    List<RunRow> listQueuedRuns(UUID batchId);
    List<RunRow> listCancelledEngineRuns(UUID batchId);
    List<RunRow> listInterruptedRuns();
    boolean markRunning(UUID runId, String inputHash, String engineRunId, RunStage stage);
    boolean updateProgress(UUID runId, RunStage stage, String metricsJson);
    boolean markPendingReview(UUID runId, String draftPayloadJson, String metricsJson);
    record PublicationIntent(String payloadHash, String actor, OffsetDateTime recordedAt, boolean expired) {
        boolean sameAttempt(PublicationIntent other) {
            return payloadHash.equals(other.payloadHash) && java.util.Objects.equals(actor, other.actor)
                    && recordedAt.equals(other.recordedAt);
        }
    }
    List<RunRow> listPublishingRuns();
    PublicationIntent publicationIntent(UUID runId);
    void markPublishing(UUID runId, String metricsJson, String payloadHash, String actor);
    void releasePublication(UUID runId, RunStatus status);
    void markSucceeded(UUID runId, String metricsJson);
    boolean markFailed(UUID runId, String errorCode, String errorMessage, String metricsJson);
    boolean markCancelled(UUID runId);
    void dismissReview(UUID runId);
    boolean cancelBatch(UUID batchId);
    int requeueRetryable(UUID batchId);
    void finalizeBatchIfComplete(UUID batchId);
    List<RunReviewDraft> listPendingReviewDrafts(UUID batchId);
    RunReviewDraft getRunReviewDraft(UUID runId);
}
