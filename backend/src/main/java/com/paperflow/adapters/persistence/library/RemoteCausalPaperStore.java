package com.paperflow.adapters.persistence.library;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.model.CausalUnavailable;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.library.PaperDetail;
import com.paperflow.library.PaperQueryStore;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.library.PaperFilter;

import java.util.List;
import java.util.function.Consumer;

public final class RemoteCausalPaperStore implements PaperQueryStore {
    private final PaperMapper mapper;
    private final CausalPaperStatistics statistics;
    private final boolean separate;

    public RemoteCausalPaperStore(PaperMapper mapper, CausalFactReader causalFacts) {
        this(mapper, causalFacts, null, true);
    }

    public RemoteCausalPaperStore(PaperMapper mapper, CausalFactReader causalFacts,
                                  CausalReadModelStore projection, boolean separate) {
        this.mapper = mapper;
        this.separate = separate;
        this.statistics = new CausalPaperStatistics(causalFacts, projection, separate);
    }

    @Override
    public PaperDetail get(String schema, String id) {
        if (!separate) {
            return statistics.projected() ? mapper.getWithClaims(schema, id, CausalClaimSnapshot.PROJECTED) : mapper.getWithClaims(schema, id, null);
        }
        PaperDetail paper = mapper.getWithClaims(schema, id, CausalClaimSnapshot.EMPTY);
        if (paper == null || paper.paper().matchedWorkId() == null || paper.paper().matchedWorkId().isBlank()) return paper;
        if (statistics.projected()) return mapper.getWithClaims(schema, id, CausalClaimSnapshot.PROJECTED);
        return paper.withCausalClaims(statistics.count(paper.paper().matchedWorkId()));
    }

    @Override
    public PaperDetail afterWrite(String schema, String id) {
        try {
            return get(schema, id);
        } catch (CausalUnavailable unavailable) {
            // The write has committed. Omit optional statistics rather than reporting a failed mutation.
            var local = mapper.getWithClaims(schema, id, CausalClaimSnapshot.EMPTY);
            return local == null ? null : new PaperDetail(local.paper(), local.status(), null, 0, null, null, null);
        }
    }

    @Override
    public Page list(String schema, PaperFilter filter, long offset, int size) {
        if (filter.causalStatus() == null && separate && !statistics.projected()) {
            var rows = mapper.listWithClaims(schema, filter, offset, size, CausalClaimSnapshot.EMPTY);
            return new Page(enrich(rows), mapper.countWithClaims(filter, CausalClaimSnapshot.EMPTY));
        }
        // Filtering and counting must share the same remote snapshot.
        var claims = filter.causalStatus() == null && separate ? CausalClaimSnapshot.PROJECTED : statistics.claims();
        return new Page(mapper.listWithClaims(schema, filter, offset, size, claims),
                mapper.countWithClaims(filter, filter.causalStatus() == null ? CausalClaimSnapshot.EMPTY : claims));
    }

    private List<PaperDetail> enrich(List<PaperDetail> rows) {
        var ids = rows.stream().map(row -> row.paper().matchedWorkId())
                .filter(id -> id != null && !id.isBlank()).distinct().toList();
        var counts = statistics.counts(ids);
        return rows.stream().map(row -> {
            var id = row.paper().matchedWorkId();
            return id == null ? row : row.withCausalClaims(counts.getOrDefault(id, 0));
        }).toList();
    }

    @Override
    public long export(String schema, PaperFilter filter, Consumer<PaperCsvRow> output) {
        CausalClaimSnapshot claims = filter.causalStatus() == null
                ? CausalClaimSnapshot.EMPTY
                : statistics.claims();
        return mapper.exportWithClaims(schema, filter, claims, output);
    }

    @Override public List<StatusCount> activeStatusCounts() { return mapper.activeStatusCounts(); }
}
