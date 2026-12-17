package com.paperflow.fulltext;

import java.util.UUID;

public record ParseArtifact(
        UUID parseId, String paperId, long fileRevision, boolean legacy, String storagePath,
        String contentPath, String markdownPath, String originalSha256, String parserFingerprint, String manifestSha256
) {
    public CacheKey key() {
        return new CacheKey(originalSha256, parserFingerprint);
    }

    public record CacheKey(String originalSha256, String parserFingerprint) {}
}
