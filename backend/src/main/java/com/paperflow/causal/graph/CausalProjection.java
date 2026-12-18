package com.paperflow.causal.graph;

import com.paperflow.causal.graph.CausalFactReader.*;
import com.paperflow.causal.graph.CausalReadModelStore.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CausalProjection {
    private CausalProjection() {}

    public record State(Long appliedRevision, Long appliedTopicVersion, long targetTopicVersion, Instant updatedAt) {
        public boolean matches(long revision) {
            return appliedRevision != null && appliedRevision == revision
                    && appliedTopicVersion != null && appliedTopicVersion == targetTopicVersion;
        }

        public boolean permitsDelta() {
            return appliedRevision != null && matches(appliedRevision);
        }
    }

    public record Scope(Set<Long> claimIds, Set<String> workIds) {}

    public record Facts(
            long revision, Scope changed, List<EdgeProjectionRow> edges, List<PaperClaimPair> pairs,
            OverviewStats overview, List<String> methods, List<NamedCountRow> methodCounts,
            List<NamedCountRow> variableCounts, List<GlobalRelationRow> topRelations
    ) {}

    public record MainInputs(State state, Map<String, List<WorkTopicRow>> topics,
                             List<EdgeIndexRow> edges, Map<String, WorkStats> stats) {}

    public record WorkStats(long claimCount, long standardClaimCount, long variableCount) {}

    public record Update(State base, long revision, Scope changed, List<EdgeIndexRow> edges,
                         Map<String, WorkStats> stats, Map<String, String> snapshots, long indexedEdges) {}
}
