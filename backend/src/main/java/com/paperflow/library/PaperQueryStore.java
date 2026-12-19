package com.paperflow.library;

import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.paper.model.PaperStatus;

import java.util.List;
import java.util.function.Consumer;

public interface PaperQueryStore {
    PaperDetail get(String schema, String id);
    PaperDetail afterWrite(String schema, String id);
    Page list(String schema, PaperFilter filter, long offset, int size);
    long export(String schema, PaperFilter filter, Consumer<PaperCsvRow> output);
    List<StatusCount> activeStatusCounts();

    record Page(List<PaperDetail> items, long total) {}
    record StatusCount(PaperStatus status, long total) {}
}
