package com.paperflow.adapters.persistence;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.causal.model.CausalUnavailable;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.util.function.Supplier;

final class CausalPaperStatistics {
    private final CausalReadModelStore projection;
    private final CausalFactReader facts;
    private final boolean separate;

    CausalPaperStatistics(CausalFactReader facts, CausalReadModelStore projection, boolean separate) {
        this.projection = projection;
        this.facts = facts;
        this.separate = separate;
    }

    CausalClaimSnapshot claims() {
        if (projected()) return CausalClaimSnapshot.PROJECTED;
        return separate ? live(() -> CausalClaimSnapshot.from(facts)) : null;
    }

    boolean projected() {
        if (projection == null) return false;
        long revision = live(facts::datasetRevision);
        return projection.state().matches(revision);
    }

    int count(String workId) {
        return Math.toIntExact(live(() -> facts.findPaperSummary(workId)).claimRecordCount());
    }

    static <T> T live(Supplier<T> query) {
        try {
            return query.get();
        } catch (DataAccessException | TransactionException failure) {
            throw new CausalUnavailable("CAUSAL_DB_UNAVAILABLE", "因果事实库暂不可用", failure);
        }
    }
}
