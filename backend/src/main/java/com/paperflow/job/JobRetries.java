package com.paperflow.job;

import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

public final class JobRetries {
    private final JobStore jobs;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final JobSubmissions submissions;
    private final Supplier<ParseInput> parseInput;

    public JobRetries(JobStore jobs, JobJson json, TransactionTemplate transactions,
                      JobSubmissions submissions, Supplier<ParseInput> parseInput) {
        this.jobs = jobs;
        this.json = json;
        this.transactions = transactions;
        this.submissions = submissions;
        this.parseInput = parseInput;
    }

    public JobSummary retry(UUID previous, String username) {
        return transactions.execute(status -> {
            JobSummary old = jobs.require(previous);
            if (old.kind() == JobKind.PUBLISH) throw historicalPublish();
            if (!old.finishedWithFailures()) {
                throw new JobConflict("只有已完成任务的失败项可重试");
            }
            UUID id = UUID.randomUUID();
            jobs.create(id, old.kind(), username, old.scope(), previous);
            if (old.kind() == JobKind.ORIGINAL_IMPORT) jobs.confirm(id);
            var input = old.kind() == JobKind.PARSE ? parseInput.get() : null;
            if (jobs.retryFailed(id, previous, input, input == null ? null : json.write(input)) == 0) {
                throw new JobConflict("预检失败项需要修正后重新上传");
            }
            return submissions.submitted(username, "JOB_RETRY", id, List.of());
        });
    }

    public static JobConflict historicalPublish() {
        return new JobConflict("历史发布任务不能重试，请使用解析即发布");
    }
}
