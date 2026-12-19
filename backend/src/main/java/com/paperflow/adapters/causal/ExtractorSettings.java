package com.paperflow.adapters.causal;

import com.paperflow.settings.ServiceSettings.CausalConfig;
import com.paperflow.settings.ServiceSettings.ChatModelConfig;
import com.paperflow.settings.ServiceSettings.EmbeddingModelConfig;

public record ExtractorSettings(CausalConfig causal, ChatModelConfig chat, EmbeddingModelConfig embedding) {}
