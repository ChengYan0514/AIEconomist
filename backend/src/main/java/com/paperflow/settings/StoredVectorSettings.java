package com.paperflow.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.settings.ServiceSettingsService.VectorUpdate;

import java.util.Map;

final class StoredVectorSettings {
    private StoredVectorSettings() {}

    static VectorConfig merge(VectorConfig previous, VectorUpdate update) {
        if (update == null) return previous;
        return new VectorConfig(update.enabled() == null ? previous.enabled() : update.enabled(),
                update.baseUrl() == null ? previous.baseUrl() : update.baseUrl(),
                update.model() == null ? previous.model() : update.model(), previous.dimension(),
                ServiceSettingsService.resolveKey(update.apiKey(), update.clearApiKey(), previous.apiKey()));
    }

    static VectorConfig read(JsonNode node, VectorConfig fallback, SecretBox secrets) {
        return new VectorConfig(node.path("enabled").asBoolean(fallback.enabled()),
                node.path("baseUrl").asText(fallback.baseUrl()), node.path("model").asText(fallback.model()),
                fallback.dimension(), node.has("apiKeyEnc") ? secrets.decrypt(node.path("apiKeyEnc").asText()) : fallback.apiKey());
    }

    static Map<String, Object> encode(VectorConfig config, SecretBox secrets) {
        return Map.of("enabled", config.enabled(), "baseUrl", config.baseUrl(),
                "model", config.model(), "apiKeyEnc", secrets.encrypt(config.apiKey()));
    }
}
