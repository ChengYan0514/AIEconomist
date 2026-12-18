package com.paperflow.causal.graph;

import com.paperflow.causal.graph.CausalFactReader.OverviewStats;
import com.paperflow.causal.graph.CausalFactReader.PaperClaimPair;
import com.paperflow.causal.graph.CausalProjection.Scope;
import com.paperflow.causal.graph.CausalProjection.WorkStats;
import com.paperflow.causal.graph.CausalReadModelStore.EdgeIndexRow;

import java.util.*;

final class CausalProjectionTotals {
    private final Map<Long, EdgeTotals> edges = new HashMap<>();
    private final Map<String, WorkStats> works = new HashMap<>();

    CausalProjectionTotals(List<PaperClaimPair> pairs) {
        Map<String, WorkTotals> perWork = new HashMap<>();
        for (var pair : pairs) {
            edges.computeIfAbsent(pair.claimId(), ignored -> new EdgeTotals(pair)).add(pair);
            perWork.computeIfAbsent(pair.workId(), ignored -> new WorkTotals()).add(pair);
        }
        perWork.forEach((work, sum) -> works.put(work, sum.stats()));
    }

    boolean matchesOverview(OverviewStats stats) {
        return stats.totalClaimRecords() == works.values().stream().mapToLong(WorkStats::claimCount).sum()
                && stats.totalPapers() == works.size() && stats.totalStandardClaims() >= edges.size();
    }

    boolean matchesEdges(List<EdgeIndexRow> rows) {
        return rows.size() == edges.size() && rows.stream().allMatch(row -> {
            var expected = edges.get(row.claimId());
            return expected != null && expected.matches(row);
        });
    }

    boolean matchesUnchangedWorks(Map<String, WorkStats> previous, Scope scope) {
        return unchanged(works, scope).equals(unchanged(previous, scope));
    }

    Map<String, WorkStats> stats(Scope scope) {
        if (scope == null) return works;
        Map<String, WorkStats> changed = new HashMap<>();
        scope.workIds().forEach(work -> {
            if (works.containsKey(work)) changed.put(work, works.get(work));
        });
        return changed;
    }

    private static Map<String, WorkStats> unchanged(Map<String, WorkStats> stats, Scope scope) {
        var result = new HashMap<>(stats);
        scope.workIds().forEach(result::remove);
        return result;
    }

    private static final class EdgeTotals {
        private final PaperClaimPair first;
        private long claims;
        private long papers;

        EdgeTotals(PaperClaimPair first) {
            this.first = first;
        }

        void add(PaperClaimPair pair) {
            claims += pair.recordCount();
            papers++;
        }

        boolean matches(EdgeIndexRow row) {
            return claims == row.recordCount() && papers == row.paperCount()
                    && claims == row.positiveCount() + row.negativeCount() + row.nullCount() + row.mixedCount()
                    && Objects.equals(first.causeStandard(), row.causeStandard())
                    && Objects.equals(first.effectStandard(), row.effectStandard());
        }
    }

    private static final class WorkTotals {
        private long claims;
        private long standardClaims;
        private final Set<String> variables = new HashSet<>();

        void add(PaperClaimPair pair) {
            claims += pair.recordCount();
            standardClaims++;
            if (pair.causeStandard() != null) variables.add(pair.causeStandard());
            if (pair.effectStandard() != null) variables.add(pair.effectStandard());
        }

        WorkStats stats() {
            return new WorkStats(claims, standardClaims, variables.size());
        }
    }
}
