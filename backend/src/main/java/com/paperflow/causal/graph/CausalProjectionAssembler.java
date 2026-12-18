package com.paperflow.causal.graph;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.graph.CausalProjection.*;
import com.paperflow.causal.graph.CausalReadModelStore.EdgeIndexRow;

import java.util.*;

import static com.paperflow.causal.graph.CausalProjectionBuilder.*;
import static com.paperflow.causal.graph.CausalReadModelRefresher.*;

final class CausalProjectionAssembler {
    private static final Comparator<EdgeIndexRow> EDGE_ORDER = Comparator.comparingLong(EdgeIndexRow::recordCount)
            .reversed().thenComparing(Comparator.comparingLong(EdgeIndexRow::paperCount).reversed())
            .thenComparingLong(EdgeIndexRow::claimId);
    private final ObjectMapper json;

    CausalProjectionAssembler(ObjectMapper json) {
        this.json = json;
    }

    Update build(Facts facts, MainInputs main) {
        var changed = facts.changed();
        var recomputed = buildEdgeIndex(facts.edges(), main.topics(), facts.revision());
        var allEdges = merge(recomputed, main.edges(), changed);
        var totals = new CausalProjectionTotals(facts.pairs());
        if (!totals.matchesOverview(facts.overview()) || !totals.matchesEdges(allEdges)
                || (changed != null && !totals.matchesUnchangedWorks(main.stats(), changed))) {
            return null;
        }
        var fields = buildFieldAnalysis(facts.pairs(), main.topics(), facts.methodCounts(), facts.variableCounts(),
                facts.topRelations());
        var summary = buildSummary(facts.overview(), rankSubfields(allEdges), facts.methods(), facts.revision(), null);
        Map<String, String> snapshots = Map.of(KEY_SUMMARY, write(summary), KEY_DEFAULT_GRAPH, write(defaultGraph(allEdges)),
                KEY_FIELDS, write(fields));
        return new Update(main.state(), facts.revision(), changed, recomputed, totals.stats(changed),
                snapshots, allEdges.size());
    }

    private static List<EdgeIndexRow> merge(List<EdgeIndexRow> recomputed, List<EdgeIndexRow> previous, Scope changed) {
        if (changed == null) return recomputed;
        var rows = new ArrayList<>(recomputed);
        previous.stream().filter(row -> !changed.claimIds().contains(row.claimId())).forEach(rows::add);
        rows.sort(EDGE_ORDER);
        return rows;
    }

    private static CausalGraphModels.GraphData defaultGraph(List<EdgeIndexRow> edges) {
        return buildGraph(edges.stream()
                        .filter(edge -> edge.recordCount() >= DEFAULT_GRAPH_MIN_RECORDS
                                && edge.diversity() >= DEFAULT_GRAPH_MIN_DIVERSITY)
                        .limit(DEFAULT_GRAPH_MAX_EDGES).toList(), DEFAULT_GRAPH_MAX_NODES);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot serialize causal snapshot", error);
        }
    }
}
