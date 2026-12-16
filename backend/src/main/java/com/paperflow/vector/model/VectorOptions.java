package com.paperflow.vector.model;

import java.time.Duration;

public record VectorOptions(String collection, int claimBatchSize, int embedBatchSize, int embedConcurrency,
                            int upsertBatchSize, int upsertConcurrency, int syncConcurrency,
                            int targetChars, int overlapChars, Duration timeout) {
    public static final int DIMENSION = 2048;

    public VectorOptions {
        if (collection == null || !collection.matches("[A-Za-z_][A-Za-z_0-9]{0,127}")) {
            throw new IllegalArgumentException("Milvus 集合名称无效");
        }
        range(claimBatchSize, 256);
        range(embedBatchSize, 512);
        range(embedConcurrency, 32);
        range(upsertBatchSize, 1000);
        range(upsertConcurrency, 16);
        range(syncConcurrency, 32);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("向量服务超时必须大于零");
        }
    }

    private static void range(int value, int max) {
        if (value < 1 || value > max) throw new IllegalArgumentException("向量批量大小或并发数超出范围");
    }
}
