package com.paperflow.fulltext;

import java.util.List;
import java.util.UUID;

public interface FullTextStore {
    ParseArtifact artifact(UUID id);
    String legacyContent(String paperId);
    int addArtifact(ParseArtifact artifact);
    String originalSha256(String paperId);
    int backfillSha256(String paperId, long revision, String path, String sha256);
    boolean takeCache(ParseArtifact.CacheKey key, UUID owner);
    UUID cachedArtifact(ParseArtifact.CacheKey key);
    int renewCache(ParseArtifact.CacheKey key, UUID owner);
    boolean lockCache(ParseArtifact.CacheKey key, UUID owner);
    int completeCache(ParseArtifact.CacheKey key, UUID owner, UUID parseId);
    int releaseCache(ParseArtifact.CacheKey key, UUID owner);
    int copyBlocks(UUID from, UUID to);
    boolean referencesDirectory(String path);
    List<ContentBlock> storedBlocks(UUID parseId);
    long countStoredBlocks(UUID parseId);
    List<String> migrationTargets(String after, int limit);
    boolean legacyReady(String paperId);
    int addBlocks(UUID parseId, List<ContentBlock> blocks);
    int markPublished(String paperId, UUID parseId);
    List<ContentBlock> blocks(UUID parseId, int size, long offset);
    long countBlocks(UUID parseId);
    ContentBlock block(UUID parseId, int sequence);
    List<ContentBlock> legacyBlocks(String paperId, int size, long offset);
    long countLegacy(String paperId);
    ContentBlock legacyBlock(String paperId, int sequence);
}
