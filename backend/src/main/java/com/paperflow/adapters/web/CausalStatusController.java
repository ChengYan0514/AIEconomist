package com.paperflow.adapters.web;

import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalOverview;
import com.paperflow.causal.model.CausalOverviewStats;
import com.paperflow.causal.model.PaperCausalStatus;
import com.paperflow.paper.model.CausalStatus;
import com.paperflow.paper.model.PaperNotFound;
import com.paperflow.paper.model.PaperStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/causal")
public class CausalStatusController {
    private static final String PAPER_STATUS_SQL = """
            SELECT p.paper_id, p.matched_work_id, p.source_id, p.title, p.status AS fulltext_status,
                   r.run_id, r.batch_id, r.status AS run_status, r.error_code, r.error_message
            FROM v2_paper_read p
            LEFT JOIN LATERAL (
                SELECT run_id, batch_id, status, error_code, error_message
                FROM v2_causal_run
                WHERE paper_id = p.paper_id
                ORDER BY updated_at DESC LIMIT 1
            ) r ON true
            WHERE p.paper_id = ?
            """;

    private final JdbcTemplate jdbc;
    private final CausalFactReader causalFacts;
    private final CausalOverview overview;

    public CausalStatusController(JdbcTemplate jdbc, CausalFactReader causalFacts, CausalOverview overview) {
        this.jdbc = jdbc;
        this.causalFacts = causalFacts;
        this.overview = overview;
    }

    @GetMapping("/overview-stats")
    public CausalOverviewStats overviewStats(@RequestParam(required = false) String sourceId) {
        return overview.overviewStats(sourceId);
    }

    @GetMapping("/papers/status/{paperId}")
    public PaperCausalStatus paperStatus(@PathVariable String paperId) {
        var rows = jdbc.query(PAPER_STATUS_SQL, (rs, i) -> {
            String workId = rs.getString("matched_work_id");
            PaperStatus fulltextStatus = PaperStatus.valueOf(rs.getString("fulltext_status"));
            String runStatus = rs.getString("run_status");
            int claimCount = loadClaimCount(workId);
            CausalStatus status = CausalStatus.resolve(runStatus, claimCount, fulltextStatus, workId);
            return new PaperCausalStatus(
                    rs.getString("paper_id"), workId, rs.getString("source_id"), rs.getString("title"),
                    status.name(), claimCount, rs.getObject("batch_id", UUID.class),
                    rs.getObject("run_id", UUID.class), rs.getString("error_code"), rs.getString("error_message"));
        }, paperId);
        if (rows.isEmpty()) throw new PaperNotFound();
        return rows.get(0);
    }

    private int loadClaimCount(String workId) {
        if (workId == null || workId.isBlank()) return 0;
        var summary = causalFacts.findPaperSummary(workId);
        return summary == null ? 0 : Math.toIntExact(summary.claimRecordCount());
    }
}
