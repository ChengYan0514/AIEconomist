package com.paperflow.library;

import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.model.VectorStatus;

import java.time.OffsetDateTime;

public record PaperDetail(Paper paper, PaperStatus status, CausalStatus causalStatus, int causalClaimCount,
                          VectorStatus vectorStatus, Integer vectorChunkCount, OffsetDateTime vectorizedAt) {
    public PaperDetail withCausalClaims(int claimCount) {
        if (claimCount <= 0) return this;
        var resolved = switch (causalStatus) {
            case EXTRACTING, PENDING_REVIEW -> causalStatus;
            default -> CausalStatus.EXTRACTED;
        };
        return new PaperDetail(paper, status, resolved, claimCount, vectorStatus, vectorChunkCount, vectorizedAt);
    }
}
