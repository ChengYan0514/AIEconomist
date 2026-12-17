package com.paperflow.adapters.web;

import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.PaperFilter;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.model.VectorStatus;

import java.util.Locale;

record PaperFilters(String q, String sourceId, Integer yearFrom, Integer yearTo,
                    PaperStatus status, CausalStatus causalStatus, String archived, VectorStatus vectorStatus) {
    PaperFilter toFilter(String collection) {
        return new PaperFilter(q, sourceId, yearFrom, yearTo, status, causalStatus, archiveFilter(), vectorStatus, collection);
    }

    private Boolean archiveFilter() {
        if (archived == null) return false;
        return switch (archived.strip().toLowerCase(Locale.ROOT)) {
            case "all" -> null;
            case "true", "on", "yes", "1" -> true;
            case "", "false", "off", "no", "0" -> false;
            default -> throw new IllegalArgumentException("归档范围必须为 true、false 或 all");
        };
    }
}
