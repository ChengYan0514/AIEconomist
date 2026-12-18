package com.paperflow.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.model.IngestionMode;
import com.paperflow.settings.ServiceSettings.*;
import com.paperflow.settings.ServiceSettingsStore.StoredSettings;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

public final class StoredSettingsCodec {
    private final ServiceSettings defaults;
    private final SecretBox secrets;
    private final ObjectMapper json;

    public StoredSettingsCodec(ServiceSettings defaults, SecretBox secrets, ObjectMapper json) {
        this.defaults = defaults;
        this.secrets = secrets;
        this.json = json;
    }

    SettingsSnapshot decode(StoredSettings stored) {
        if (stored == null || stored.valueJson() == null || stored.valueJson().isBlank()) {
            return SettingsSnapshot.initial(defaults, false);
        }
        try {
            JsonNode root = json.readTree(stored.valueJson());
            MineruConfig mineru = readMineru(root.path("mineru"));
            CausalConfig causal = readCausal(root.path("causal"));
            ChatModelConfig chat = readChat(root.path("chat"));
            EmbeddingModelConfig emb = readEmbedding(root.path("embedding"));
            var vector = StoredVectorSettings.read(root.path("vector"), defaults.vector(), secrets);
            var loaded = new ServiceSettings(mineru, causal, chat, emb, vector, stored.updatedAt(), stored.updatedBy());
            return SettingsSnapshot.loaded(loaded, defaults, root);
        } catch (Exception ignored) {
            return SettingsSnapshot.initial(defaults, true);
        }
    }

    private MineruConfig readMineru(JsonNode node) {
        var d = defaults.mineru();
        URI url = text(node, "url") != null ? ServiceSettings.parseHttpUri(text(node, "url"), "MinerU 服务地址") : d.url();
        String tier = node.has("tier") ? node.path("tier").asText("") : d.tier();
        int timeout = node.hasNonNull("timeoutSeconds") ? node.path("timeoutSeconds").asInt(d.timeoutSeconds()) : d.timeoutSeconds();
        return new MineruConfig(url, tier, timeout);
    }

    private CausalConfig readCausal(JsonNode node) {
        var d = defaults.causal();
        boolean enabled = node.hasNonNull("enabled") ? node.path("enabled").asBoolean(d.enabled()) : d.enabled();
        URI url = text(node, "url") != null ? ServiceSettings.parseHttpUri(text(node, "url"), "因果抽取引擎地址") : d.url();
        IngestionMode mode = IngestionMode.parse(text(node, "defaultMode"), d.defaultMode());
        int maxCalls = node.hasNonNull("maxCalls") ? node.path("maxCalls").asInt(d.maxCalls()) : d.maxCalls();
        return new CausalConfig(enabled, url, mode, maxCalls);
    }

    private ChatModelConfig readChat(JsonNode node) {
        var d = defaults.chat();
        String baseUrl = node.has("baseUrl") ? node.path("baseUrl").asText("") : d.baseUrl();
        String model = node.has("model") ? node.path("model").asText("") : d.model();
        String apiKey = node.has("apiKeyEnc") ? secrets.decrypt(node.path("apiKeyEnc").asText("")) : d.apiKey();
        boolean thinking = node.hasNonNull("enableThinking") ? node.path("enableThinking").asBoolean(d.enableThinking()) : d.enableThinking();
        ThinkingStyle style = ThinkingStyle.parse(text(node, "thinkingStyle"), d.thinkingStyle());
        return new ChatModelConfig(baseUrl, model, apiKey, thinking, style);
    }

    private EmbeddingModelConfig readEmbedding(JsonNode node) {
        var d = defaults.embedding();
        String baseUrl = node.has("baseUrl") ? node.path("baseUrl").asText("") : d.baseUrl();
        String model = node.has("model") ? node.path("model").asText("") : d.model();
        String apiKey = node.has("apiKeyEnc") ? secrets.decrypt(node.path("apiKeyEnc").asText("")) : d.apiKey();
        return new EmbeddingModelConfig(baseUrl, model, apiKey);
    }

    String encode(ServiceSettings s) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("mineru", Map.of("url", s.mineru().url().toString(), "tier", s.mineru().tier(), "timeoutSeconds", s.mineru().timeoutSeconds()));
        root.put("causal", Map.of("enabled", s.causal().enabled(), "url", s.causal().url().toString(),
                "defaultMode", s.causal().defaultMode().name(), "maxCalls", s.causal().maxCalls()));
        root.put("chat", Map.of("baseUrl", s.chat().baseUrl(), "model", s.chat().model(),
                "apiKeyEnc", secrets.encrypt(s.chat().apiKey()),
                "enableThinking", s.chat().enableThinking(), "thinkingStyle", s.chat().thinkingStyle().name()));
        root.put("embedding", Map.of("baseUrl", s.embedding().baseUrl(), "model", s.embedding().model(),
                "apiKeyEnc", secrets.encrypt(s.embedding().apiKey())));
        root.put("vector", StoredVectorSettings.encode(s.vector(), secrets));
        try { return json.writeValueAsString(root); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child == null || child.isNull() || child.asText().isBlank() ? null : child.asText();
    }
}
