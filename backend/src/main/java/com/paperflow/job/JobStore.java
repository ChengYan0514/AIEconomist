package com.paperflow.job;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface JobStore {
    int create(UUID id, JobKind kind, String username, String scope, UUID retryOf);
    int addItems(List<JobItem> items);
    JobSummary get(UUID id);

    default JobSummary require(UUID id) {
        JobSummary job = get(id);
        if (job == null) throw new JobNotFound();
        return job;
    }

    List<JobSummary> list(JobKind kind, String state, int size, long offset);
    long count(JobKind kind, String state);
    List<JobItem> items(UUID id, String state, int size, long offset);
    long countItems(UUID id, String state);
    List<PaperJobRecord> paperHistory(String paperId, int size, long offset);
    long countPaperHistory(String paperId);
    int confirm(UUID id);
    int queueReady(UUID id);
    int markReadyDuplicates(UUID id, String key, Map<Integer, String> duplicates);
    boolean fence(UUID id, int sequence);
    String archiveStatus(UUID archive);
    int retryFailed(UUID id, UUID previous, ParseInput parse, String input);
    int deferParse(UUID id, int sequence);
    String parseCheckpoint(String hash, String fingerprint, String service, long revision);
    List<ClaimedJob> claim(JobKind queue, int limit, long seconds);
    List<ClaimedJob> expireClaims();
    int renew(UUID id, int sequence, long seconds, java.time.OffsetDateTime deadline);
    boolean claimActive(UUID id, int sequence);
    int checkpoint(UUID id, int sequence, String result);
    int finish(UUID id, int sequence, String paperId, String state, String message, String result);
}
