package com.paperflow.adapters.web;

import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.PaperFilter;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.model.VectorStatus;

record PaperFilters(String q, String sourceId, Integer yearFrom, Integer yearTo,
                    PaperStatus status, CausalStatus causalStatus, Boolean archived, VectorStatus vectorStatus) {
    PaperFilter toFilter() {
        return toFilter(null);
    }

    PaperFilter toFilter(String collection) {
        return new PaperFilter(q, sourceId, yearFrom, yearTo, status, causalStatus, Boolean.TRUE.equals(archived), collection == null ? null : vectorStatus, collection);
    }
}
