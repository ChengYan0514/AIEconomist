package com.paperflow.vector.model;

public final class EmbeddingVectors {
    private EmbeddingVectors() {}

    public static float[] normalize(float[] vector) {
        if (vector.length != VectorOptions.DIMENSION) throw invalid();
        double squared = 0;
        for (float value : vector) {
            if (!Float.isFinite(value)) throw invalid();
            squared += (double) value * value;
        }
        if (squared == 0) throw invalid();
        double norm = Math.sqrt(squared);
        for (int i = 0; i < vector.length; i++) vector[i] = (float) (vector[i] / norm);
        return vector;
    }

    public static double cosine(float[] normalized, float[] sample) {
        normalize(sample);
        double cosine = 0;
        for (int i = 0; i < sample.length; i++) cosine += (double) normalized[i] * sample[i];
        return cosine;
    }

    public static VectorException invalid() {
        return new VectorException("INVALID_EMBEDDING", "嵌入向量须为 2048 维、有限值且范数非零");
    }
}
