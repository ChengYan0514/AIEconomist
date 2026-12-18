package com.paperflow.adapters.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.paperflow.paper.model.CausalStatus;
import com.paperflow.library.PaperDetail;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.model.VectorRows.Detail;
import com.paperflow.vector.model.VectorStatus;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PaperView(
        String paperId, String sourceId, String sourceName, Integer year, String title, String authors,
        String doi, String url, String provider, String originalName, String originalType, Long originalSize,
        long version, long revision, boolean archived, boolean legacy, boolean hasOriginal, String matchedWorkId,
        UUID latestParseId, UUID publishedParseId, PaperStatus status,
        @JsonInclude(JsonInclude.Include.NON_NULL) CausalStatus causalStatus,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer causalClaimCount, OffsetDateTime updatedAt,
        VectorStatus vectorStatus, Integer vectorChunkCount, OffsetDateTime vectorizedAt
) {
    static PaperView from(PaperDetail detail, boolean hasOriginal) {
        return from(detail, hasOriginal, null);
    }

    static PaperView from(PaperDetail detail, boolean hasOriginal, Detail vector) {
        var paper = detail.paper();
        boolean indexed = vector != null && vector.vectorStatus() == VectorStatus.INDEXED;
        return new PaperView(paper.paperId(), paper.sourceId(), paper.sourceName(), paper.year(), paper.title(),
                paper.authors(), paper.doi(), paper.url(), paper.provider(), paper.originalName(), paper.originalType(),
                paper.originalSize(), paper.version(), paper.revision(), paper.archived(), paper.legacy(), hasOriginal,
                paper.matchedWorkId(), paper.latestParseId(), paper.publishedParseId(), detail.status(),
                detail.causalStatus(), detail.causalStatus() == null ? null : detail.causalClaimCount(), paper.updatedAt(),
                vector == null ? detail.vectorStatus() : vector.vectorStatus(),
                vector == null ? detail.vectorChunkCount() : (indexed ? Integer.valueOf(vector.vectorChunkCount()) : null),
                vector == null ? detail.vectorizedAt() : (indexed ? vector.vectorizedAt() : null));
    }
}
