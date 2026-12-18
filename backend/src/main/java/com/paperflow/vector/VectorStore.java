package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.ClaimedJob;
import com.paperflow.job.JobItemKey;
import com.paperflow.vector.model.VectorRows.*;

import java.util.Iterator;
import java.util.List;
import java.util.UUID;

public interface VectorStore {
    List<Detail> details(String collection, String[] ids);
    List<Count> counts(String collection);
    List<PaperSnapshot> snapshots(String[] ids);
    interface BlockReader extends Iterator<BlockRow>, AutoCloseable {
        @Override void close();
    }

    BlockReader blocks(String[] rows);
    List<SearchPaper> searchPapers(String collection, String[] ids);
    List<PaperSnapshot> syncCandidates(String after, int limit);
    List<SearchPaper> keyOwners(String[] ids);
    List<String> lockPapers(String[] ids);
    int claimLegacy(String collection, String[] rows);

    List<ClaimedJob> claim(String kind, int limit, String collection);
    List<JobItem> expire();
    List<JobItem> lockClaims(String[] rows);
    int finish(String[] rows);
    List<JobItemKey> auditFinished(String[] rows);
    UUID activeSync(String key);
    List<JobItem> cancelPaper(String paperId);

    List<String> publish(String collection, String model, String[] rows);
    int failures(String collection, String model, String[] rows);
    int remove(String paperId, String snapshotHash, String collection);
    int registerWrites(String[] rows);
    List<JobItemKey> lockWrites(String[] rows);
    int forgetWrites(String[] rows);
    List<WriteAttempt> abandonedWrites(long graceSeconds);
    int scheduleWrites(String[] rows, long delaySeconds);
    List<CleanupRow> cleanupBatch(String[] ids);
    int acknowledgeCleanup(String paperId, String targets);
}
