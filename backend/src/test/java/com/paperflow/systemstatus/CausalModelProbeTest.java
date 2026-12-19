package com.paperflow.systemstatus;

import com.paperflow.causal.model.IngestionMode;
import com.paperflow.settings.ServiceSettings;
import com.paperflow.settings.ServiceSettings.CausalConfig;
import com.paperflow.settings.ServiceSettings.ChatModelConfig;
import com.paperflow.settings.ServiceSettings.EmbeddingModelConfig;
import com.paperflow.settings.ServiceSettings.MineruConfig;
import com.paperflow.settings.ThinkingStyle;
import com.paperflow.systemstatus.SystemStatus.Dependency;
import com.paperflow.systemstatus.SystemStatus.Probe;
import com.paperflow.systemstatus.SystemStatus.State;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CausalModelProbeTest {

    @Test
    void returnsNotCheckedWhenCausalExtractionIsDisabled() {
        var settings = settings(false, IngestionMode.STANDARDIZED,
                new ChatModelConfig("", "", "", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", ""));
        var chat = CausalModelProbe.checkChat(settings);
        var embedding = CausalModelProbe.checkEmbedding(settings);

        assertThat(chat.state()).isEqualTo(State.NOT_CHECKED);
        assertThat(chat.message()).isEqualTo("因果抽取未启用");
        assertThat(embedding.state()).isEqualTo(State.NOT_CHECKED);
        assertThat(embedding.message()).isEqualTo("因果抽取未启用");
    }

    @Test
    void validatesRemoteAndLocalChatModelConfigurations() {
        var cloudReady = CausalModelProbe.checkChat(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(cloudReady.state()).isEqualTo(State.HEALTHY);
        assertThat(cloudReady.message()).isEqualTo("云端接口与密钥已配置");

        var cloudMissingKey = CausalModelProbe.checkChat(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(cloudMissingKey.state()).isEqualTo(State.UNAVAILABLE);
        assertThat(cloudMissingKey.message()).isEqualTo("云端接口未配置 API Key");

        var localKeyless = CausalModelProbe.checkChat(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("http://host.docker.internal:8000/v1", "Qwen/Qwen3-14B", "", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(localKeyless.state()).isEqualTo(State.HEALTHY);
        assertThat(localKeyless.message()).isEqualTo("本地接口已配置（免密模式）");

        var localWithKey = CausalModelProbe.checkChat(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("http://127.0.0.1:8000/v1", "Qwen/Qwen3-14B", "local-token", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(localWithKey.state()).isEqualTo(State.HEALTHY);
        assertThat(localWithKey.message()).isEqualTo("本地接口与密钥已配置");

        var unconfigured = CausalModelProbe.checkChat(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("", "", "", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(unconfigured.state()).isEqualTo(State.UNAVAILABLE);
        assertThat(unconfigured.message()).isEqualTo("未配置接口地址或模型名称");
    }

    @Test
    void validatesEmbeddingModelWithRawAndStandardizedModes() {
        var rawBlank = CausalModelProbe.checkEmbedding(settings(true, IngestionMode.RAW,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(rawBlank.state()).isEqualTo(State.NOT_CHECKED);
        assertThat(rawBlank.message()).isEqualTo("未配置（仅 STW 标准变量模式需要）");

        var rawPartial = CausalModelProbe.checkEmbedding(settings(true, IngestionMode.RAW,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("https://api.siliconflow.cn/v1", "", "")));
        assertThat(rawPartial.state()).isEqualTo(State.UNAVAILABLE);
        assertThat(rawPartial.message()).isEqualTo("接口地址或模型名称不完整");

        var stdBlank = CausalModelProbe.checkEmbedding(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", "")));
        assertThat(stdBlank.state()).isEqualTo(State.UNAVAILABLE);
        assertThat(stdBlank.message()).isEqualTo("未配置接口地址或模型名称");

        var cloudReady = CausalModelProbe.checkEmbedding(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("https://api.siliconflow.cn/v1", "BAAI/bge-m3", "sk-emb")));
        assertThat(cloudReady.state()).isEqualTo(State.HEALTHY);
        assertThat(cloudReady.message()).isEqualTo("云端接口与密钥已配置");

        var localReady = CausalModelProbe.checkEmbedding(settings(true, IngestionMode.STANDARDIZED,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("http://localhost:11434/v1", "bge-m3", "")));
        assertThat(localReady.state()).isEqualTo(State.HEALTHY);
        assertThat(localReady.message()).isEqualTo("本地接口已配置（免密模式）");
    }

    @Test
    void systemStatusHandlesDiagnosticProbeTimestampsCorrectly() {
        var enabledSettings = settings(true, IngestionMode.RAW,
                new ChatModelConfig("https://api.deepseek.com/v1", "deepseek-flash", "sk-test", false, ThinkingStyle.AUTO),
                new EmbeddingModelConfig("", "", ""));
        var config = new SystemStatus.Configuration(
                "2.0.0", 1024, 2048, 100,
                true, "RAW", 500,
                "deepseek-flash", "https://api.deepseek.com/v1", true, false, false, "THINKING_OBJECT",
                "", "", false, false,
                false, "sit_chunks_v3", "qwen3-embed-8b", 2048);

        try (var status = new SystemStatus(List.of(
                Probe.diagnostic(Dependency.CAUSAL_CHAT_MODEL, () -> CausalModelProbe.checkChat(enabledSettings)),
                Probe.diagnostic(Dependency.CAUSAL_EMBEDDING_MODEL, () -> CausalModelProbe.checkEmbedding(enabledSettings))
        ), config)) {
            var report = status.refresh();
            assertThat(report.checks()).hasSize(2);
            assertThat(report.checks().get(0).state()).isEqualTo(State.HEALTHY);
            assertThat(report.checks().get(0).checkedAt()).isNotNull();
            assertThat(report.checks().get(1).state()).isEqualTo(State.NOT_CHECKED);
            assertThat(report.checks().get(1).checkedAt()).isNull();
        }
    }

    private static ServiceSettings settings(
            boolean causalEnabled, IngestionMode mode, ChatModelConfig chat, EmbeddingModelConfig embedding
    ) {
        return new ServiceSettings(
                new MineruConfig(URI.create("http://127.0.0.1:18002"), "", 3600),
                new CausalConfig(causalEnabled, URI.create("http://127.0.0.1:18003"), mode, 2000),
                chat, embedding, null, null
        );
    }
}
