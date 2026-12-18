package com.paperflow.causal.extraction;

import com.paperflow.causal.extraction.CausalExtractionModels.ClaimPayloadRow;

import java.util.List;
import java.util.UUID;

public interface CausalFactWriter {
    record PublishOutcome(boolean alreadyApplied, int rowCount) {}

    record Receipt(String payloadHash, String workId, int rowCount) {
        public void verify(String expectedWorkId, String expectedHash) {
            if (!workId.equals(expectedWorkId) || !payloadHash.equals(expectedHash)) {
                throw new IllegalStateException("PUBLICATION_HASH_CONFLICT: 同一发布键的载荷摘要冲突");
            }
        }
    }

    Receipt findReceipt(UUID runId);
    PublishOutcome publishIdempotently(UUID runId, String workId, String payloadHash, List<ClaimPayloadRow> rows);
}
