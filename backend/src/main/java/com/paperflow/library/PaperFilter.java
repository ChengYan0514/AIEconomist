package com.paperflow.library;

import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.paper.model.PaperStatus;

import com.paperflow.vector.model.VectorStatus;

public record PaperFilter(
        String q, String sourceId, Integer yearFrom, Integer yearTo, PaperStatus status,
        CausalStatus causalStatus, Boolean archived, VectorStatus vectorStatus, String vectorCollection
) {
    public PaperFilter(String q, String sourceId, Integer yearFrom, Integer yearTo, PaperStatus status, boolean archived) {
        this(q, sourceId, yearFrom, yearTo, status, null, archived);
    }

    public PaperFilter(String q, String sourceId, Integer yearFrom, Integer yearTo, PaperStatus status,
                       CausalStatus causalStatus, boolean archived) {
        this(q, sourceId, yearFrom, yearTo, status, causalStatus, archived, null, null);
    }

    public PaperFilter {
        q = q == null || q.isBlank() ? null : q.strip();
        if (q != null && q.length() > 200) throw new IllegalArgumentException("搜索词最多 200 个字符");
        sourceId = sourceId == null || sourceId.isBlank() ? null : PaperMetadata.source(sourceId);
        PaperMetadata.validateYears(yearFrom, yearTo);
    }
}
