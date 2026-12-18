package com.paperflow.settings;

import com.paperflow.causal.model.IngestionMode;
import com.paperflow.settings.ServiceSettings.*;

public record SettingsUpdate(MineruUpdate mineru, CausalUpdate causal, ChatUpdate chat,
                             EmbeddingUpdate embedding, VectorUpdate vector) {
    public SettingsUpdate(MineruUpdate mineru, CausalUpdate causal, ChatUpdate chat, EmbeddingUpdate embedding) {
        this(mineru, causal, chat, embedding, null);
    }

    ServiceSettings apply(ServiceSettings current) {
        return new ServiceSettings(
                mineru == null ? current.mineru() : mineru.apply(current.mineru()),
                causal == null ? current.causal() : causal.apply(current.causal()),
                chat == null ? current.chat() : chat.apply(current.chat()),
                embedding == null ? current.embedding() : embedding.apply(current.embedding()),
                vector == null ? current.vector() : vector.apply(current.vector()),
                current.updatedAt(), current.updatedBy());
    }

    public record MineruUpdate(String url, String tier, Integer timeoutSeconds) {
        MineruConfig apply(MineruConfig previous) {
            return new MineruConfig(url == null ? previous.url() : ServiceSettings.parseHttpUri(url, "MinerU 服务地址"),
                    tier == null ? previous.tier() : tier,
                    timeoutSeconds == null ? previous.timeoutSeconds() : timeoutSeconds);
        }
    }

    public record CausalUpdate(Boolean enabled, String url, String defaultMode, Integer maxCalls) {
        CausalConfig apply(CausalConfig previous) {
            return new CausalConfig(enabled == null ? previous.enabled() : enabled,
                    url == null ? previous.url() : ServiceSettings.parseHttpUri(url, "因果抽取引擎地址"),
                    IngestionMode.parse(defaultMode, previous.defaultMode()),
                    maxCalls == null ? previous.maxCalls() : maxCalls);
        }
    }

    public record ChatUpdate(String baseUrl, String model, String apiKey, boolean clearApiKey,
                             Boolean enableThinking, String thinkingStyle) {
        ChatModelConfig apply(ChatModelConfig previous) {
            return new ChatModelConfig(baseUrl == null ? previous.baseUrl() : baseUrl,
                    model == null ? previous.model() : model,
                    resolveKey(apiKey, clearApiKey, previous.apiKey()),
                    enableThinking == null ? previous.enableThinking() : enableThinking,
                    ThinkingStyle.parse(thinkingStyle, previous.thinkingStyle()));
        }
    }

    public record EmbeddingUpdate(String baseUrl, String model, String apiKey, boolean clearApiKey) {
        EmbeddingModelConfig apply(EmbeddingModelConfig previous) {
            return new EmbeddingModelConfig(baseUrl == null ? previous.baseUrl() : baseUrl,
                    model == null ? previous.model() : model,
                    resolveKey(apiKey, clearApiKey, previous.apiKey()));
        }
    }

    public record VectorUpdate(Boolean enabled, String baseUrl, String model, String apiKey, boolean clearApiKey) {
        VectorConfig apply(VectorConfig previous) {
            return new VectorConfig(enabled == null ? previous.enabled() : enabled,
                    baseUrl == null ? previous.baseUrl() : baseUrl,
                    model == null ? previous.model() : model, previous.dimension(),
                    resolveKey(apiKey, clearApiKey, previous.apiKey()));
        }
    }

    static String resolveKey(String incoming, boolean clear, String previous) {
        if (clear) return "";
        return incoming != null && !incoming.isBlank() ? incoming.strip() : previous;
    }
}
