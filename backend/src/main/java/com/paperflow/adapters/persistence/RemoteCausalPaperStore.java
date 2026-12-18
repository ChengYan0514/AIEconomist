package com.paperflow.adapters.persistence;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.paper.manage.PaperStore;
import com.paperflow.paper.manage.PaperJobTarget;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.paper.model.PaperFilter;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.paper.model.StoredOriginal;

import java.util.List;
import java.util.function.Consumer;

public final class RemoteCausalPaperStore implements PaperStore {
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
    public Paper get(String schema, String id) {
        if (!separate) {
            return statistics.projected() ? mapper.getWithClaims(schema, id, CausalClaimSnapshot.PROJECTED) : mapper.get(schema, id);
        }
        Paper paper = mapper.getWithClaims(schema, id, CausalClaimSnapshot.EMPTY);
        if (paper == null || paper.matchedWorkId() == null || paper.matchedWorkId().isBlank()) return paper;
        if (statistics.projected()) return mapper.getWithClaims(schema, id, CausalClaimSnapshot.PROJECTED);
        return paper.withCausalClaims(statistics.count(paper.matchedWorkId()));
    }

    @Override
    public List<Paper> getMany(String schema, List<String> ids) {
        return mapper.getManyWithClaims(schema, ids, statistics.claims());
    }

    @Override
    public List<Paper> list(String schema, PaperFilter filter, long offset, int size) {
        return mapper.listWithClaims(schema, filter, offset, size, statistics.claims());
    }

    @Override
    public long export(String schema, PaperFilter filter, Consumer<PaperCsvRow> output) {
        CausalClaimSnapshot claims = filter.causalStatus() == null
                ? CausalClaimSnapshot.EMPTY
                : statistics.claims();
        return mapper.exportWithClaims(schema, filter, claims, output);
    }

    @Override
    public long count(PaperFilter filter) {
        CausalClaimSnapshot claims = filter.causalStatus() == null
                ? CausalClaimSnapshot.EMPTY
                : statistics.claims();
        return mapper.countWithClaims(filter, claims);
    }

    @Override public List<StatusCount> activeStatusCounts() { return mapper.activeStatusCounts(); }

    @Override public List<IdentityRow> atSourceYear(String sourceId, int year) { return mapper.atSourceYear(sourceId, year); }
    @Override
    public List<PaperJobTarget> jobTargets(String[] ids, String sourceId, Integer yearFrom, Integer yearTo, int limit, String kind) {
        return mapper.jobTargets(ids, sourceId, yearFrom, yearTo, limit, kind);
    }

    @Override
    public List<BatchIdentity> identities(List<SourceYear> ranges, String[] ids) { return mapper.identities(ranges, ids); }
    @Override public boolean sourceExists(String schema, String sourceId) { return mapper.sourceExists(schema, sourceId); }
    @Override public int add(String id, PaperMetadata data, StoredOriginal file) { return mapper.add(id, data, file); }
    @Override public int lock(String id) { return mapper.lock(id); }
    @Override public int edit(String id, PaperMetadata data) { return mapper.edit(id, data); }
    @Override public int archive(String id, boolean archived) { return mapper.archive(id, archived); }
    @Override public int replace(String id, StoredOriginal file) { return mapper.replace(id, file); }
}
