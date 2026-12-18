package com.paperflow.adapters.causal;

import com.paperflow.settings.ServiceSettings;

import java.util.LinkedHashMap;
import java.util.Map;

final class CausalEngineModelOverrides {
    static Map<String, Object> from(ServiceSettings current) {
        if (current == null) return Map.of();
        Map<String, Object> cfg = new LinkedHashMap<>();
        var chat = current.chat();
        if (chat.configured() || !chat.apiKey().isBlank()) {
            Map<String, Object> ch = modelSection(chat.baseUrl(), chat.model(), chat.apiKey());
            ch.put("enableThinking", chat.enableThinking());
            ch.put("thinkingStyle", chat.thinkingStyle().name());
            cfg.put("chat", ch);
        }
        var emb = current.embedding();
        if (emb.configured() || !emb.apiKey().isBlank()) {
            cfg.put("embedding", modelSection(emb.baseUrl(), emb.model(), emb.apiKey()));
        }
        return cfg;
    }

    private static Map<String, Object> modelSection(String baseUrl, String model, String apiKey) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (!baseUrl.isBlank()) map.put("baseUrl", baseUrl);
        if (!model.isBlank()) map.put("model", model);
        if (!apiKey.isBlank()) map.put("apiKey", apiKey); else map.put("clearApiKey", true);
        return map;
    }

    private CausalEngineModelOverrides() {}
}
