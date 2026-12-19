package com.paperflow.adapters.persistence.library;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.paper.journal.JournalStore;
import com.paperflow.paper.journal.JournalSummary;
import com.paperflow.paper.journal.JournalYearStats;

import java.util.List;

public final class RemoteCausalJournalStore implements JournalStore {
    private final JournalMapper mapper;
    private final CausalPaperStatistics statistics;

    public RemoteCausalJournalStore(JournalMapper mapper, CausalFactReader causalFacts) {
        this(mapper, causalFacts, null, true);
    }

    public RemoteCausalJournalStore(JournalMapper mapper, CausalFactReader causalFacts,
                                    CausalReadModelStore projection, boolean separate) {
        this.mapper = mapper;
        this.statistics = new CausalPaperStatistics(causalFacts, projection, separate);
    }

    @Override
    public List<JournalSummary> listAll(String schema) {
        return mapper.listAllWithClaims(schema, statistics.claims());
    }

    @Override
    public JournalSummary get(String schema, String sourceId) {
        var claims = statistics.claimsForSource(() -> mapper.matchedWorks(sourceId));
        return mapper.getWithClaims(schema, sourceId, claims);
    }

    @Override
    public long importedWorksCount(String sourceId) {
        return mapper.importedWorksCount(sourceId);
    }

    @Override
    public List<JournalYearStats> years(String sourceId) {
        return mapper.years(sourceId);
    }
}
