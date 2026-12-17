package com.paperflow.causal.graph;

import com.paperflow.causal.model.CausalOverviewStats;

public interface CausalOverview {
    CausalOverviewStats overviewStats(String sourceId);
}
