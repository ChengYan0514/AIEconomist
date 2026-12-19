package com.paperflow.vector;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.paper.model.PaperNotFound;
import com.paperflow.vector.model.VectorRows.Detail;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;

public final class VectorRemoval {
    private final VectorStore store;
    private final VectorCleanup cleanup;
    private final VectorSearchService queries;
    private final TransactionTemplate transactions;
    private final AuditLog audit;

    public VectorRemoval(VectorStore store, VectorCleanup cleanup, VectorSearchService queries,
                         TransactionTemplate transactions, AuditLog audit) {
        this.store = store;
        this.cleanup = cleanup;
        this.queries = queries;
        this.transactions = transactions;
        this.audit = audit;
    }

    public Detail remove(String id, String actor) {
        var detail = transactions.execute(status -> {
            String[] ids = {id};
            if (store.lockPapers(ids).isEmpty()) throw new PaperNotFound();
            var paper = store.snapshots(ids).get(0);
            store.remove(id, paper.snapshotHash(), queries.collection());
            var canceled = store.cancelPaper(id);
            audit.record(actor, "PAPER_VECTOR_REMOVE", "PAPER", id, AuditOutcome.SUCCEEDED, Map.of("canceledItems", canceled.size()));
            return queries.detail(id);
        });
        cleanup.request();
        return detail;
    }
}
