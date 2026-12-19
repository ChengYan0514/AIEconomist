package com.paperflow.causal.graph;

import com.paperflow.causal.model.CausalOverviewStats;
import com.paperflow.causal.model.PaperCausalStatus;

public interface CausalOverview {
    CausalOverviewStats overviewStats(String sourceId);
    PaperCausalStatus paperStatus(String paperId);
}
