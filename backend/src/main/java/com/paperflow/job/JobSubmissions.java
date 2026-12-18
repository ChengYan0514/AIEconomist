package com.paperflow.job;

import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

public final class JobSubmissions {
    private final JobStore jobs;
    private final JobTargets targets;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final JobAudit audit;
    private final JobNotifications notifications;

    public JobSubmissions(JobStore jobs, JobTargets targets, JobJson json, TransactionTemplate transactions,
                          JobAudit audit, JobNotifications notifications) {
        this.jobs = jobs;
        this.targets = targets;
        this.json = json;
        this.transactions = transactions;
        this.audit = audit;
        this.notifications = notifications;
    }

    public JobSummary start(JobRequest request, String username) {
        return transactions.execute(status -> {
            UUID id = UUID.randomUUID();
            List<JobItem> inputs = targets.prepare(id, request);
            if (inputs.isEmpty()) throw new JobConflict("当前范围没有可处理的论文");
            Object scope = request.paperIds().isEmpty() ? request : Map.of("selectedCount", request.paperIds().size());
            if (request.kind() == JobKind.VECTORIZE && !request.paperIds().isEmpty()) {
                scope = Map.of("selectedCount", request.paperIds().size(), "force", request.force());
            }
            jobs.create(id, request.kind(), username, json.write(scope), null);
            addItems(inputs);
            return submitted(username, "JOB_SUBMIT", id, inputs);
        });
    }

    public JobSummary preflight(UUID id, String username, String filename, List<JobItem> inputs) {
        return transactions.execute(status -> {
            jobs.create(id, JobKind.ORIGINAL_IMPORT, username, json.write(Map.of("filename", filename)), null);
            addItems(inputs);
            return submitted(username, "JOB_PREFLIGHT", id, inputs);
        });
    }

    public JobSummary confirm(UUID id, String username, String duplicateKey,
                              Function<List<JobItem>, Map<Integer, String>> duplicates) {
        return transactions.execute(status -> {
            JobSummary job = jobs.require(id);
            if (job.kind() != JobKind.ORIGINAL_IMPORT) throw new JobConflict("此任务无需确认");
            if (job.confirmedAt() != null) return job;
            if (job.ready() == 0) throw new JobConflict("没有通过预检的记录");
            if (jobs.confirm(id) != 1) return jobs.require(id);
            var ready = jobs.items(id, "READY", 3000, 0);
            var existing = duplicates.apply(ready);
            if (!existing.isEmpty() && jobs.markReadyDuplicates(id, duplicateKey, existing) != existing.size()) {
                throw new JobConflict("预检结果已变化");
            }
            if (jobs.queueReady(id) != ready.size()) {
                throw new JobConflict("预检结果已变化");
            }
            return submitted(username, "JOB_SUBMIT", id, List.of());
        });
    }

    JobSummary submitted(String actor, String action, UUID id, List<JobItem> inputs) {
        JobSummary job = jobs.require(id);
        audit.submitted(actor, action, job);
        inputs.forEach(item -> audit.checked(actor, item));
        if (job.queued() > 0) notifications.afterCommit(job.kind());
        return job;
    }

    public String archiveStatus(UUID archive) {
        return jobs.archiveStatus(archive);
    }

    private void addItems(List<JobItem> inputs) {
        for (int start = 0; start < inputs.size(); start += 500) {
            jobs.addItems(inputs.subList(start, Math.min(start + 500, inputs.size())));
        }
    }
}
