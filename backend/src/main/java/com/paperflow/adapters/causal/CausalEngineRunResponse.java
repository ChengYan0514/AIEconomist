package com.paperflow.adapters.causal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.extraction.CausalExtractionModels.EngineRunStatus;
import com.paperflow.causal.extraction.CausalExtractionModels.RunMetrics;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class CausalEngineRunResponse {
    static EngineRunStatus decode(ObjectMapper json, String runId, JsonNode node) throws IOException {
        JsonNode usage = node.path("usage");
        List<String> models = new ArrayList<>();
        usage.path("modelVersions").forEach(m -> { if (m.isTextual()) models.add(m.asText()); });
        RunMetrics metrics = new RunMetrics(
                usage.path("claimCount").asInt(node.path("result").path("claimCount").asInt(0)),
                usage.path("collisionCount").asInt(node.path("result").path("collisionCount").asInt(0)),
                usage.path("calls").asInt(0),
                usage.path("tokens").asInt(0),
                List.copyOf(models));
        String resultJson = node.hasNonNull("result") ? json.writeValueAsString(node.get("result")) : null;
        return new EngineRunStatus(runId, node.path("status").asText("RUNNING"),
                node.path("stage").asText("PREPARE"), metrics, resultJson,
                node.path("errorCode").asText(null), node.path("errorMessage").asText(null));
    }

    private CausalEngineRunResponse() {}
}
