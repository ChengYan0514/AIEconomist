package com.paperflow.job;

import java.util.UUID;

public record ClaimedJob(
        UUID jobId, JobKind kind, int sequence, String target, String paperId, Long fileRevision, Long recordVersion,
        String input, String state, String message, String result, String username
) {
    public JobItem item() {
        return new JobItem(jobId, kind, sequence, target, paperId, fileRevision, recordVersion, input, state, message, result);
    }
}
