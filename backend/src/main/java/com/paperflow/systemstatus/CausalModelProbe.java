package com.paperflow.systemstatus;

import com.paperflow.causal.model.IngestionMode;
import com.paperflow.settings.ServiceSettings;
import com.paperflow.settings.ThinkingStyle;
import com.paperflow.systemstatus.SystemStatus.Outcome;
import com.paperflow.systemstatus.SystemStatus.State;

public final class CausalModelProbe {
    private static final String DISABLED = "因果抽取未启用";

    private CausalModelProbe() {}

    public static Outcome checkChat(ServiceSettings settings) {
        if (!settings.causal().enabled()) return new Outcome(State.NOT_CHECKED, DISABLED);
        var chat = settings.chat();
        if (!chat.configured()) return new Outcome(State.UNAVAILABLE, "未配置接口地址或模型名称");
        return evaluateEndpoint(chat.baseUrl(), chat.apiKey());
    }

    public static Outcome checkEmbedding(ServiceSettings settings) {
        if (!settings.causal().enabled()) return new Outcome(State.NOT_CHECKED, DISABLED);
        var embedding = settings.embedding();
        if (!embedding.configured()) {
            boolean partiallyConfigured = !embedding.baseUrl().isBlank() || !embedding.model().isBlank();
            if (partiallyConfigured) return new Outcome(State.UNAVAILABLE, "接口地址或模型名称不完整");
            if (settings.causal().defaultMode() == IngestionMode.RAW) {
                return new Outcome(State.NOT_CHECKED, "未配置（仅 STW 标准变量模式需要）");
            }
            return new Outcome(State.UNAVAILABLE, "未配置接口地址或模型名称");
        }
        return evaluateEndpoint(embedding.baseUrl(), embedding.apiKey());
    }

    private static Outcome evaluateEndpoint(String baseUrl, String apiKey) {
        boolean local = ThinkingStyle.isLocalUrl(baseUrl);
        boolean hasKey = !apiKey.isBlank();
        if (local) {
            return new Outcome(State.HEALTHY, hasKey ? "本地接口与密钥已配置" : "本地接口已配置（免密模式）");
        }
        if (!hasKey) return new Outcome(State.UNAVAILABLE, "云端接口未配置 API Key");
        return new Outcome(State.HEALTHY, "云端接口与密钥已配置");
    }
}
