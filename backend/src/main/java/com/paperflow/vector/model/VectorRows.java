package com.paperflow.vector.model;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class VectorRows {
    private VectorRows() {}

    public record Detail(String paperId, VectorStatus vectorStatus, String source, int vectorChunkCount,
                         String collectionName, String modelName, OffsetDateTime vectorizedAt,
                         String lastError, boolean cleanupPending) {
        public int dimension() { return VectorOptions.DIMENSION; }
    }

    public record PaperSnapshot(String paperId, boolean legacy, String sourceId, Integer year, String doi,
                                long revision, UUID publishedParseId, boolean eligible, String matchedWorkId,
                                long version, String snapshotHash, long vectorVersion, String vectorState,
                                String vectorSource, String chunkPrefix, int chunkCount, String storedSnapshot,
                                String contentHash, String collectionName, String modelName, String cleanupTargets) {
        public boolean sameSnapshot(String collection) {
            return "INDEXED".equals(vectorState) && collection.equals(collectionName) && snapshotHash.equals(storedSnapshot);
        }
    }

    public record SearchPaper(String paperId, String matchedWorkId, String title, String authors, long revision,
                              UUID publishedParseId, String source, String chunkPrefix, int chunkCount) {}
    public record Count(VectorStatus status, long total) {}
    public record BlockTarget(String paperId, UUID parseId) {}
    public record WriteAttempt(UUID jobId, int sequence, String paperId, String collectionName,
                               String chunkPrefix, boolean published) {}
    public record BlockRow(String paperId, long sequence, String type, String text) {}
    public record CleanupRow(String paperId, String targets, String activeKey) {}
    public record LegacyClaim(String paperId, String snapshotHash, long version, String prefix, int chunkCount) {}
}
