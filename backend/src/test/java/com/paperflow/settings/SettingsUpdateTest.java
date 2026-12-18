package com.paperflow.settings;

import com.paperflow.causal.model.IngestionMode;
import com.paperflow.settings.ServiceSettings.*;
import com.paperflow.settings.SettingsUpdate.*;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SettingsUpdateTest {
    private final ServiceSettings previous = new ServiceSettings(
            new MineruConfig(URI.create("http://parser"), "basic", 60),
            new CausalConfig(true, URI.create("http://extractor"), IngestionMode.RAW, 15),
            new ChatModelConfig("http://chat", "model", "saved", true, ThinkingStyle.AUTO),
            new EmbeddingModelConfig("http://embedding", "model", "saved"),
            new VectorConfig(true, "http://vector", "model", 2048, "saved"), null, null);

    @Test
    void partialUpdatesRetainDefaultsAndClearOverridesSuppliedKeys() {
        var changes = new SettingsUpdate(new MineruUpdate(null, "", null), new CausalUpdate(false, null, null, null),
                new ChatUpdate(null, null, "  ", false, false, null),
                new EmbeddingUpdate(null, null, "replacement", true),
                new VectorUpdate(null, null, " next ", "replacement", true));

        var updated = changes.apply(previous);

        assertThat(updated.mineru()).isEqualTo(new MineruConfig(previous.mineru().url(), "", 60));
        assertThat(updated.causal()).isEqualTo(new CausalConfig(false, previous.causal().url(), IngestionMode.RAW, 15));
        assertThat(updated.chat().apiKey()).isEqualTo("saved");
        assertThat(updated.chat().enableThinking()).isFalse();
        assertThat(updated.embedding().apiKey()).isEmpty();
        assertThat(updated.vector()).isEqualTo(new VectorConfig(true, "http://vector", "next", 2048, ""));
    }

    @Test
    void invalidOverridesAreRejectedBeforeSaving() {
        var changes = new SettingsUpdate(null, new CausalUpdate(null, null, null, 0), null, null, null);
        assertThatThrownBy(() -> changes.apply(previous)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("单篇模型调用上限");
    }
}
