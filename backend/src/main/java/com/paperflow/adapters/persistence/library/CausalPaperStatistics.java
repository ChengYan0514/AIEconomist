package com.paperflow.adapters.persistence.library;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.causal.model.CausalUnavailable;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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

    CausalClaimSnapshot claimsForSource(Supplier<List<String>> works) {
        if (projected()) return CausalClaimSnapshot.PROJECTED;
        if (!separate) return null;
        var ids = works.get();
        return live(() -> CausalClaimSnapshot.from(facts.paperClaimCounts(ids)));
    }

    Map<String, Integer> counts(List<String> workIds) {
        if (workIds.isEmpty()) return Map.of();
        return live(() -> facts.paperClaimCounts(workIds)).stream()
                .collect(Collectors.toMap(CausalFactReader.NamedCountRow::name, row -> Math.toIntExact(row.count())));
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
