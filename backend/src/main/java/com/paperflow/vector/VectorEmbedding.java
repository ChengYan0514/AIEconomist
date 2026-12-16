package com.paperflow.vector;

import com.paperflow.settings.ServiceSettings.VectorConfig;

import java.util.List;

public interface VectorEmbedding {
    List<float[]> embed(VectorConfig config, List<String> texts);
}
