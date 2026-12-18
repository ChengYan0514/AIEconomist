package com.paperflow.systemstatus;

import com.paperflow.settings.ServiceSettings;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.settings.SettingsSnapshot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public final class ConfigurationOverview {
    public record Item(String key, String label, String module, String layer, String target,
                       String value, String source, String startup) {}
    public record Report(Instant checkedAt, Instant savedAt, List<String> warnings, List<Item> items) {}
    private record Field(String name, Object value) {}

    private final List<Item> startup;
    private final ServiceSettingsService settings;
    private final Predicate<ServiceSettings.MineruConfig> deployed;

    public ConfigurationOverview(List<Item> startup, ServiceSettingsService settings,
                                 Predicate<ServiceSettings.MineruConfig> deployed) {
        this.startup = List.copyOf(startup);
        this.settings = settings;
        this.deployed = deployed;
    }

    public Report read() {
        var snapshot = settings.snapshot();
        var warnings = new ArrayList<String>();
        if (snapshot.invalid()) warnings.add("数据库中的服务配置无法加载，本实例正使用启动值。请核对后再保存。");
        if (!deployed.test(snapshot.current().mineru())) {
            warnings.add("MinerU 地址与启动绑定不一致或部署版本无效，解析会被拒绝。请同步服务地址与启动环境并核对部署版本。");
        }
        var items = startup.stream().map(item -> effective(item, snapshot)).toList();
        if (items.stream().anyMatch(i -> i.key().equals("PAPERFLOW_SETTINGS_SECRET") && i.value().equals("兼容派生"))) {
            warnings.add("当前使用派生主密钥。修改数据库或初始管理员密码前，请先安排已保存 API Key 的迁移。");
        }
        return new Report(Instant.now(), snapshot.current().updatedAt(), warnings, items);
    }

    private Item effective(Item item, SettingsSnapshot snapshot) {
        if (!item.layer().equals("服务")) return item;
        var field = field(item.key(), snapshot.current());
        boolean saved = snapshot.stored().contains(item.target() + "." + field.name());
        String initial = saved && !field.name().equals("apiKeyEnc")
                ? display(field(item.key(), snapshot.defaults())) + " · " + item.source() : null;
        return new Item(item.key(), item.label(), item.module(), item.layer(), item.target(),
                display(field), saved ? "数据库" : item.source(), initial);
    }

    private static String display(Field field) {
        String value = field.value().toString();
        if (field.name().equals("apiKeyEnc")) return value.isBlank() ? "未设置" : "已设置";
        if (field.name().equals("tier") && value.isBlank()) return "引擎默认";
        return value.isBlank() ? "未设置" : value;
    }

    private static Field field(String key, ServiceSettings s) {
        return switch (key) {
            case "PAPERFLOW_MINERU_URL" -> new Field("url", s.mineru().url());
            case "PAPERFLOW_MINERU_TIER" -> new Field("tier", s.mineru().tier());
            case "PAPERFLOW_MINERU_TIMEOUT" -> new Field("timeoutSeconds", s.mineru().timeoutSeconds() + " 秒");
            case "PAPERFLOW_CAUSAL_ENABLED" -> new Field("enabled", s.causal().enabled());
            case "PAPERFLOW_CAUSAL_ENGINE_URL" -> new Field("url", s.causal().url());
            case "PAPERFLOW_CAUSAL_DEFAULT_MODE" -> new Field("defaultMode", s.causal().defaultMode());
            case "PAPERFLOW_CAUSAL_MAX_CALLS" -> new Field("maxCalls", s.causal().maxCalls());
            case "CAUSAL_CHAT_BASE_URL" -> new Field("baseUrl", s.chat().baseUrl());
            case "CAUSAL_CHAT_MODEL" -> new Field("model", s.chat().model());
            case "CAUSAL_CHAT_API_KEY" -> new Field("apiKeyEnc", s.chat().apiKey());
            case "CAUSAL_ENABLE_THINKING" -> new Field("enableThinking", s.chat().enableThinking());
            case "CAUSAL_THINKING_STYLE" -> new Field("thinkingStyle", s.chat().thinkingStyle());
            case "CAUSAL_EMBEDDING_BASE_URL" -> new Field("baseUrl", s.embedding().baseUrl());
            case "CAUSAL_EMBEDDING_MODEL" -> new Field("model", s.embedding().model());
            case "CAUSAL_EMBEDDING_API_KEY" -> new Field("apiKeyEnc", s.embedding().apiKey());
            case "PAPERFLOW_VECTOR_ENABLED" -> new Field("enabled", s.vector().enabled());
            case "VECTOR_EMBEDDING_BASE_URL" -> new Field("baseUrl", s.vector().baseUrl());
            case "VECTOR_EMBEDDING_MODEL" -> new Field("model", s.vector().model());
            case "VECTOR_EMBEDDING_API_KEY" -> new Field("apiKeyEnc", s.vector().apiKey());
            default -> throw new IllegalArgumentException(key);
        };
    }
}
