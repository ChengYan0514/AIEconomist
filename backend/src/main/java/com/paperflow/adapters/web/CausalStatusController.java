package com.paperflow.adapters.web;

import com.paperflow.causal.graph.CausalOverview;
import com.paperflow.causal.model.CausalOverviewStats;
import com.paperflow.causal.model.PaperCausalStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/causal")
public class CausalStatusController {
    private final CausalOverview overview;

    public CausalStatusController(CausalOverview overview) {
        this.overview = overview;
    }

    @GetMapping("/overview-stats")
    public CausalOverviewStats overviewStats(@RequestParam(required = false) String sourceId) {
        return overview.overviewStats(sourceId);
    }

    @GetMapping("/papers/status/{paperId}")
    public PaperCausalStatus paperStatus(@PathVariable String paperId) {
        return overview.paperStatus(paperId);
    }
}
