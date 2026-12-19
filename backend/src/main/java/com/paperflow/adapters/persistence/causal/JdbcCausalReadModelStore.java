package com.paperflow.adapters.persistence.causal;

import com.paperflow.causal.graph.CausalFactReader.NamedCountRow;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.causal.graph.CausalProjection.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

public final class JdbcCausalReadModelStore implements CausalReadModelStore {
    private final JdbcTemplate jdbc;
    private final JdbcCausalProjectionStore projection;
    private final JdbcCausalWorkMetaQuery metaQuery;

    public JdbcCausalReadModelStore(JdbcTemplate jdbc, TransactionTemplate transactions, String openalexSchema) {
        this.jdbc = jdbc;
        this.metaQuery = new JdbcCausalWorkMetaQuery(jdbc, openalexSchema);
        this.projection = new JdbcCausalProjectionStore(jdbc, transactions, metaQuery);
    }

    @Override
    public SnapshotRow findSnapshot(String key) {
        var rows = jdbc.query("""
                SELECT snapshot_key, revision, payload::text, refreshed_at
                FROM v2_causal_snapshot WHERE snapshot_key = ?
                """, (rs, i) -> new SnapshotRow(rs.getString(1), rs.getLong(2), rs.getString(3),
                rs.getTimestamp(4).toInstant()), key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override public State state() { return projection.state(); }

    @Override public MainInputs projectionInputs(Collection<String> works, boolean incremental) {
        return projection.inputs(works, incremental);
    }

    @Override public Instant apply(Update update) { return projection.apply(update); }

    @Override
    public List<EdgeIndexRow> queryEdges(GraphQuery query) {
        StringBuilder sql = new StringBuilder("""
                SELECT claim_id, cause_standard, effect_standard, record_count, paper_count, diversity,
                       positive_count, negative_count, null_count, mixed_count, subfields, revision
                FROM v2_causal_edge_index WHERE record_count >= ? AND diversity >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(query.minRecordCount());
        params.add(query.minDiversity());
        if (query.minPaperCount() != null) { sql.append(" AND paper_count >= ?"); params.add(query.minPaperCount()); }
        if (query.query() != null) {
            sql.append(" AND (lower(cause_standard) LIKE ? ESCAPE '\\' OR lower(effect_standard) LIKE ? ESCAPE '\\')");
            String like = "%" + CausalFactSql.escapeLike(query.query()) + "%";
            params.add(like);
            params.add(like);
        }
        if (!query.subfields().isEmpty()) {
            sql.append(" AND subfields && ?::text[]");
            params.add(JdbcCausalWorkMetaQuery.textArrayParam(query.subfields().toArray(String[]::new)));
        }
        sql.append(" ORDER BY record_count DESC, paper_count DESC, claim_id ASC LIMIT ?");
        params.add(query.limit());
        return jdbc.query(sql.toString(), EDGE_ROW, params.toArray());
    }

    @Override
    public List<NamedCountRow> searchVariables(String query, int limit) {
        String escaped = CausalFactSql.escapeLike(query);
        String contains = "%" + escaped + "%";
        String prefix = escaped + "%";
        return jdbc.query("""
                SELECT variable, SUM(cnt) AS total FROM (
                    SELECT cause_standard AS variable, SUM(record_count) AS cnt FROM v2_causal_edge_index
                    WHERE lower(cause_standard) LIKE ? ESCAPE '\\' GROUP BY cause_standard
                    UNION ALL
                    SELECT effect_standard AS variable, SUM(record_count) AS cnt FROM v2_causal_edge_index
                    WHERE lower(effect_standard) LIKE ? ESCAPE '\\' GROUP BY effect_standard
                ) h
                GROUP BY variable
                ORDER BY CASE WHEN lower(variable) LIKE ? ESCAPE '\\' THEN 0 ELSE 1 END, total DESC, variable ASC
                LIMIT ?
                """, (rs, i) -> new NamedCountRow(rs.getString(1), rs.getLong(2)), contains, contains, prefix, limit);
    }

    @Override public Map<String, WorkMeta> loadWorkMeta(Collection<String> workIds) { return metaQuery.loadWorkMeta(workIds); }
    @Override public Map<String, List<WorkTopicRow>> loadWorkTopics(Collection<String> workIds) { return metaQuery.loadWorkTopics(workIds); }
    @Override public List<WorkMeta> searchWorkMeta(String query, Collection<String> ids, int limit) { return metaQuery.searchWorkMeta(query, ids, limit); }

    static final org.springframework.jdbc.core.RowMapper<EdgeIndexRow> EDGE_ROW = (rs, i) -> new EdgeIndexRow(
            rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5),
            rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getLong(10),
            stringList(rs.getArray(11)), rs.getLong(12));

    private static List<String> stringList(Array array) throws SQLException {
        if (array == null) return List.of();
        return array.getArray() instanceof String[] items ? Arrays.asList(items) : List.of();
    }
}
