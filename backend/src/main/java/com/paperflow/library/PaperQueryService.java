package com.paperflow.library;

import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.paper.model.PaperNotFound;
import com.paperflow.paper.model.PaperStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class PaperQueryService {
    private final PaperQueryStore papers;
    private final String openalexSchema;
    private final TransactionTemplate exportTransactions;

    public PaperQueryService(PaperQueryStore papers, String openalexSchema, TransactionTemplate transactions) {
        this.papers = papers;
        this.openalexSchema = openalexSchema;
        this.exportTransactions = new TransactionTemplate(transactions.getTransactionManager());
        this.exportTransactions.setReadOnly(true);
    }

    public PaperDetail get(String id) {
        var paper = papers.get(openalexSchema, id);
        if (paper == null) throw new PaperNotFound();
        return paper;
    }

    public PaperDetail afterWrite(String id) {
        var detail = papers.afterWrite(openalexSchema, id);
        if (detail == null) throw new PaperNotFound();
        return detail;
    }

    public List<PaperDetail> list(PaperFilter filter, long offset, int limit) {
        return papers.list(openalexSchema, filter, offset, limit);
    }

    public long count(PaperFilter filter) {
        return papers.count(filter);
    }

    public Map<PaperStatus, Long> statusCounts() {
        var counts = new EnumMap<PaperStatus, Long>(PaperStatus.class);
        for (var status : PaperStatus.values()) counts.put(status, 0L);
        papers.activeStatusCounts().forEach(row -> counts.put(row.status(), row.total()));
        return counts;
    }

    public long export(PaperFilter filter, Consumer<PaperCsvRow> output) {
        return exportTransactions.execute(status -> papers.export(openalexSchema, filter, output));
    }
}
