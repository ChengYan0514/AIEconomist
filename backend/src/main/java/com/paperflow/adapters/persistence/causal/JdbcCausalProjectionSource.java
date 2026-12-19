package com.paperflow.adapters.persistence.causal;

import com.paperflow.causal.graph.CausalProjection.Facts;
import com.paperflow.causal.graph.CausalProjection.Scope;
import com.paperflow.causal.graph.CausalProjectionSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

import static com.paperflow.causal.graph.CausalProjectionBuilder.OVERVIEW_MIN_RECORDS;

public final class JdbcCausalProjectionSource implements CausalProjectionSource {
    private final JdbcTemplate jdbc;
    private final JdbcCausalFactReader facts;
    private final TransactionTemplate snapshot;

    public JdbcCausalProjectionSource(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.facts = new JdbcCausalFactReader(jdbc);
        this.snapshot = readSnapshot(transactions);
    }

    static TransactionTemplate readSnapshot(TransactionTemplate transactions) {
        var template = new TransactionTemplate(transactions.getTransactionManager());
        template.setReadOnly(true);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    @Override
    public long revision() {
        return facts.datasetRevision();
    }

    @Override
    public Facts capture(Long appliedRevision) {
        return snapshot.execute(status -> {
            long revision = revision();
            Scope delta = changes(appliedRevision, revision);
            var edges = delta == null ? facts.listAllEdgeProjections() : facts.listEdgeProjections(delta.claimIds());
            return new Facts(revision, delta, edges, facts.listPaperClaimPairs(), facts.overview(OVERVIEW_MIN_RECORDS),
                    facts.listMethods(), facts.listGlobalMethodCounts(), facts.listGlobalVariableCounts(10),
                    facts.listGlobalRelations(8));
        });
    }

    private Scope changes(Long applied, long revision) {
        if (applied == null || revision <= applied || !CausalFactSql.hasChangeLog(jdbc)) return null;
        return jdbc.query("""
                SELECT revision, work_id, old_claim_ids, new_claim_ids FROM causal_projection_change
                WHERE revision > ? AND revision <= ? ORDER BY revision
                """, rs -> {
            Set<Long> claimIds = new HashSet<>();
            Set<String> workIds = new HashSet<>();
            long last = applied;
            while (rs.next()) {
                if (rs.getLong(1) != ++last) return null;
                workIds.add(rs.getString(2));
                if (!addIds(rs, 3, claimIds) || !addIds(rs, 4, claimIds)) return null;
            }
            return last == revision ? new Scope(Set.copyOf(claimIds), Set.copyOf(workIds)) : null;
        }, applied, revision);
    }

    private static boolean addIds(ResultSet rs, int column, Set<Long> ids) throws SQLException {
        var array = rs.getArray(column);
        try {
            if (!(array.getArray() instanceof Long[] values) || Arrays.asList(values).contains(null)) return false;
            Collections.addAll(ids, values);
            return true;
        } finally {
            array.free();
        }
    }
}
