package com.paperflow.adapters.persistence.causal;

import com.paperflow.causal.graph.CausalProjection.*;
import com.paperflow.causal.graph.CausalReadModelStore.EdgeIndexRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

final class JdbcCausalProjectionStore {
    private static final String SELECT_STATE = """
            SELECT applied_fact_revision, applied_topic_version, target_topic_version, updated_at
            FROM v2_causal_projection_state WHERE singleton
            """;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;
    private final TransactionTemplate transactions;
    private final JdbcCausalWorkMetaQuery topics;

    JdbcCausalProjectionStore(JdbcTemplate jdbc, TransactionTemplate transactions, JdbcCausalWorkMetaQuery topics) {
        this.jdbc = jdbc;
        this.topics = topics;
        this.snapshot = JdbcCausalProjectionSource.readSnapshot(transactions);
        this.transactions = new TransactionTemplate(transactions.getTransactionManager());
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    State state() {
        return state(false);
    }

    private State state(boolean lock) {
        return jdbc.queryForObject(SELECT_STATE + (lock ? " FOR UPDATE" : ""), (rs, i) -> {
            var time = rs.getTimestamp(4);
            return new State(rs.getObject(1, Long.class), rs.getObject(2, Long.class),
                    rs.getLong(3), time == null ? null : time.toInstant());
        });
    }

    MainInputs inputs(Collection<String> works, boolean incremental) {
        return snapshot.execute(status -> new MainInputs(state(), topics.loadWorkTopics(works),
                incremental ? allEdges() : List.of(), incremental ? allStats() : Map.of()));
    }

    Instant apply(Update update) {
        return transactions.execute(status -> {
            State current = state(true);
            if (!current.equals(update.base()) || (current.appliedRevision() != null
                    && current.appliedRevision() > update.revision())) return null;
            replaceRows(update);
            Instant completed = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
            saveSnapshots(update, completed);
            jdbc.update("""
                    UPDATE v2_causal_projection_state SET applied_fact_revision = ?,
                        applied_topic_version = target_topic_version, updated_at = ? WHERE singleton
                    """, update.revision(), Timestamp.from(completed));
            return completed;
        });
    }

    private void replaceRows(Update update) {
        if (update.changed() == null) {
            jdbc.update("DELETE FROM v2_causal_edge_index");
            jdbc.update("DELETE FROM v2_causal_paper_stats");
        } else {
            var ids = CausalFactSql.bigintArray(update.changed().claimIds());
            var workIds = JdbcCausalWorkMetaQuery.textArrayParam(update.changed().workIds().toArray(String[]::new));
            jdbc.update("DELETE FROM v2_causal_edge_index WHERE claim_id = ANY(?)", ids);
            jdbc.update("DELETE FROM v2_causal_paper_stats WHERE work_id = ANY(?)", workIds);
        }
        insertEdges(update.edges());
        jdbc.batchUpdate("""
                INSERT INTO v2_causal_paper_stats (work_id, claim_count, standard_claim_count, variable_count)
                VALUES (?, ?, ?, ?)
                """, update.stats().entrySet(), 500, (ps, entry) -> {
            ps.setString(1, entry.getKey());
            ps.setLong(2, entry.getValue().claimCount());
            ps.setLong(3, entry.getValue().standardClaimCount());
            ps.setLong(4, entry.getValue().variableCount());
        });
    }

    private void saveSnapshots(Update update, Instant completed) {
        jdbc.batchUpdate("""
                INSERT INTO v2_causal_snapshot (snapshot_key, revision, payload, refreshed_at)
                VALUES (?, ?, CASE WHEN ? = 'SUMMARY'
                    THEN jsonb_set(CAST(? AS jsonb), '{version,refreshedAt}', to_jsonb(CAST(? AS timestamptz)))
                    ELSE CAST(? AS jsonb) END, ?)
                ON CONFLICT (snapshot_key) DO UPDATE SET revision = EXCLUDED.revision,
                    payload = EXCLUDED.payload, refreshed_at = EXCLUDED.refreshed_at
                """, update.snapshots().entrySet(), 3, (ps, entry) -> {
            ps.setString(1, entry.getKey());
            ps.setLong(2, update.revision());
            ps.setString(3, entry.getKey());
            ps.setString(4, entry.getValue());
            ps.setTimestamp(5, Timestamp.from(completed));
            ps.setString(6, entry.getValue());
            ps.setTimestamp(7, Timestamp.from(completed));
        });
    }

    private List<EdgeIndexRow> allEdges() {
        return jdbc.query("""
                SELECT claim_id, cause_standard, effect_standard, record_count, paper_count, diversity,
                       positive_count, negative_count, null_count, mixed_count, subfields, revision
                FROM v2_causal_edge_index
                """, JdbcCausalReadModelStore.EDGE_ROW);
    }

    private Map<String, WorkStats> allStats() {
        Map<String, WorkStats> stats = new HashMap<>();
        jdbc.query("SELECT work_id, claim_count, standard_claim_count, variable_count FROM v2_causal_paper_stats",
                rs -> { stats.put(rs.getString(1), new WorkStats(rs.getLong(2), rs.getLong(3), rs.getLong(4))); });
        return stats;
    }

    private void insertEdges(List<EdgeIndexRow> edges) {
        jdbc.batchUpdate("""
                INSERT INTO v2_causal_edge_index (claim_id, cause_standard, effect_standard, record_count,
                    paper_count, diversity, positive_count, negative_count, null_count, mixed_count, subfields, revision)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, edges, 500, (ps, row) -> {
            ps.setLong(1, row.claimId());
            ps.setString(2, row.causeStandard());
            ps.setString(3, row.effectStandard());
            ps.setLong(4, row.recordCount());
            ps.setLong(5, row.paperCount());
            ps.setLong(6, row.diversity());
            ps.setLong(7, row.positiveCount());
            ps.setLong(8, row.negativeCount());
            ps.setLong(9, row.nullCount());
            ps.setLong(10, row.mixedCount());
            ps.setArray(11, ps.getConnection().createArrayOf("text", row.subfields().toArray(String[]::new)));
            ps.setLong(12, row.revision());
        });
    }
}
