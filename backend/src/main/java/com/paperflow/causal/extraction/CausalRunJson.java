package com.paperflow.causal.extraction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.extraction.CausalExtractionModels.RunMetrics;

public record CausalRunJson(ObjectMapper mapper) {
    String write(Object value) {
        try {
            return mapper.writeValueAsString(value == null ? RunMetrics.empty() : value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot serialize causal run data", error);
        }
    }

    RunMetrics metrics(String value) {
        if (value == null) return RunMetrics.empty();
        try {
            return mapper.readValue(value, RunMetrics.class);
        } catch (JsonProcessingException error) {
            return RunMetrics.empty();
        }
    }
}
