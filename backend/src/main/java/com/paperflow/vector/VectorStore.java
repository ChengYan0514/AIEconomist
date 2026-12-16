package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.vector.model.VectorRows.*;

import java.util.List;
import java.util.UUID;

public interface VectorStore {
    List<Detail> details(String collection, String[] ids);
    List<Count> counts(String collection);
    List<PaperSnapshot> snapshots(String[] ids);
    List<BlockRow> publishedBlocks(List<UUID> parseIds);
    List<BlockRow> legacyBlocks(String[] ids);
    List<SearchPaper> searchPapers(String collection, String[] ids);
    List<PaperSnapshot> syncCandidates(String after, int limit);
    List<SearchPaper> keyOwners(String[] ids);
    List<String> lockPapers(String[] ids);
    int claimLegacy(String collection, String[] rows);

    List<JobItem> claim(String kind, int limit, String collection);
    List<JobItem> expire();
    List<JobItem> lockClaims(String[] rows);
    int extendClaims(String[] rows);
    int finish(String[] rows);
    int auditFinished(String[] rows);
    UUID activeSync(String key);
    List<JobItem> cancelPaper(String paperId);

    List<String> publish(String collection, String model, String[] rows);
    int failures(String collection, String model, String[] rows);
    int remove(String paperId, String snapshotHash, String collection);
    int addCleanup(String paperId, String collection, String prefix, String snapshotHash);
    List<CleanupRow> cleanupBatch(String[] ids);
    int acknowledgeCleanup(String paperId, String targets);
}
