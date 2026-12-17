package com.paperflow.adapters.persistence;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalOverview;
import com.paperflow.causal.model.CausalOverviewStats;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Map;

public final class JdbcCausalOverview implements CausalOverview {
    private static final String OVERVIEW_LOCAL_PREFIX = """
            WITH claimed_works AS (
                SELECT paper_id AS work_id, COUNT(*) AS claim_count
                FROM paper_claim_table
                GROUP BY paper_id
            ),
            latest_runs AS (
                SELECT DISTINCT ON (paper_id) paper_id, status
                FROM v2_causal_run
                ORDER BY paper_id, updated_at DESC
            ),
            paper_status AS (
                SELECT COALESCE(cw.claim_count, 0) AS claims,
                       lr.status AS last_run_status
                FROM v2_paper p
                LEFT JOIN claimed_works cw ON cw.work_id = p.matched_work_id
                LEFT JOIN latest_runs lr ON lr.paper_id = p.paper_id
                WHERE p.archived_at IS NULL
            """;
    private static final String OVERVIEW_LOCAL_SUFFIX = """
            )
            SELECT
                COUNT(*) FILTER (
                    WHERE COALESCE(last_run_status, '') NOT IN ('QUEUED', 'RUNNING', 'PENDING_REVIEW', 'PUBLISHING')
                      AND (claims > 0 OR last_run_status = 'SUCCEEDED')
                ) AS succeeded_papers,
                COUNT(*) FILTER (
                    WHERE last_run_status IN ('QUEUED', 'RUNNING', 'PENDING_REVIEW', 'PUBLISHING')
                ) AS active_papers,
                COUNT(*) FILTER (
                    WHERE claims = 0 AND last_run_status = 'FAILED'
                ) AS failed_papers,
                COUNT(*) FILTER (
                    WHERE claims = 0 AND (last_run_status IS NULL OR last_run_status IN ('SKIPPED', 'CANCELLED'))
                ) AS unextracted_papers,
                COALESCE(SUM(claims), 0) AS total_claims
            FROM paper_status
            """;
    private static final String OVERVIEW_REMOTE_SQL = """
            WITH latest_runs AS (
                SELECT DISTINCT ON (paper_id) paper_id, status
                FROM v2_causal_run
                ORDER BY paper_id, updated_at DESC
            )
            SELECT p.matched_work_id, lr.status AS last_run_status
            FROM v2_paper p
            LEFT JOIN latest_runs lr ON lr.paper_id = p.paper_id
            WHERE p.archived_at IS NULL
            """;
    private final JdbcTemplate jdbc;
    private final CausalFactReader causalFacts;
    private final boolean separateCausalDatasource;

    public JdbcCausalOverview(JdbcTemplate jdbc, CausalFactReader causalFacts, boolean separateCausalDatasource) {
        this.jdbc = jdbc;
        this.causalFacts = causalFacts;
        this.separateCausalDatasource = separateCausalDatasource;
    }

    @Override
    public CausalOverviewStats overviewStats(String sourceId) {
        String normalizedSource = sourceId == null || sourceId.isBlank() ? null : sourceId.strip();
        if (separateCausalDatasource) {
            return overviewStatsCrossDatasource(normalizedSource);
        }
        String sql = OVERVIEW_LOCAL_PREFIX
                + (normalizedSource == null ? "" : " AND p.source_id = ? ")
                + OVERVIEW_LOCAL_SUFFIX;
        Object[] args = normalizedSource == null ? new Object[0] : new Object[]{normalizedSource};
        return jdbc.queryForObject(sql, (rs, i) -> new CausalOverviewStats(
                rs.getLong("succeeded_papers"),
                rs.getLong("unextracted_papers"),
                rs.getLong("failed_papers"),
                rs.getLong("active_papers"),
                rs.getLong("total_claims")
        ), args);
    }

    private CausalOverviewStats overviewStatsCrossDatasource(String normalizedSource) {
        Map<String, Long> claimCounts = new HashMap<>();
        for (var row : causalFacts.listPaperClaimCounts()) {
            if (row.name() != null && row.count() > 0) claimCounts.put(row.name(), row.count());
        }
        String sql = OVERVIEW_REMOTE_SQL + (normalizedSource == null ? "" : " AND p.source_id = ? ");
        Object[] args = normalizedSource == null ? new Object[0] : new Object[]{normalizedSource};
        long[] counts = new long[5];
        jdbc.query(sql, rs -> {
            String workId = rs.getString("matched_work_id");
            String runStatus = rs.getString("last_run_status");
            long claims = workId == null ? 0L : claimCounts.getOrDefault(workId, 0L);
            counts[4] += claims;
            if ("QUEUED".equals(runStatus) || "RUNNING".equals(runStatus)
                    || "PENDING_REVIEW".equals(runStatus) || "PUBLISHING".equals(runStatus)) {
                counts[3]++;
            } else if (claims > 0 || "SUCCEEDED".equals(runStatus)) {
                counts[0]++;
            } else if ("FAILED".equals(runStatus)) {
                counts[2]++;
            } else if (runStatus == null || "SKIPPED".equals(runStatus) || "CANCELLED".equals(runStatus)) {
                counts[1]++;
            }
        }, args);
        return new CausalOverviewStats(counts[0], counts[1], counts[2], counts[3], counts[4]);
    }
}
