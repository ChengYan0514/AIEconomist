package com.paperflow.job;

import com.paperflow.fulltext.AtomicParse;
import com.paperflow.fulltext.ParseArtifact.CacheKey;
import com.paperflow.fulltext.ParseTask;
import com.paperflow.fulltext.PdfParser;
import com.paperflow.fulltext.PdfParser.Profile;
import com.paperflow.job.JobExecution.Outcome;
import com.paperflow.paper.model.PaperConflict;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class ParseJobs {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ParseJobs.class);
    private static final String PIPELINE = "atomic-parse-publish-v1";
    private final JobStore jobs;
    private final JobJson json;
    private final PdfParser parser;
    private final AtomicParse atomic;
    private final JobExecution execution;
    private final JobAudit audit;

    public ParseJobs(JobStore jobs, JobJson json, PdfParser parser, AtomicParse atomic,
                     org.springframework.transaction.support.TransactionTemplate transactions, JobAudit audit) {
        this.jobs = jobs;
        this.json = json;
        this.parser = parser;
        this.atomic = atomic;
        this.execution = new JobExecution(jobs, transactions, audit);
        this.audit = audit;
    }

    public Input input() {
        Profile profile = parser.profile();
        return new Input(PIPELINE, profile.parserFingerprint(), profile.serviceIdentity());
    }

    void run(List<ClaimedJob> claims) {
        var pending = new LinkedHashMap<ClaimedJob, AtomicParse.Pending>();
        var settled = ConcurrentHashMap.<ClaimedJob>newKeySet();
        try {
            for (var claim : claims) {
                if (Thread.currentThread().isInterrupted()) break;
                execute(claim, () -> {
                    var prepared = prepare(claim.item(), claim.username());
                    if (prepared != null) pending.put(claim, prepared);
                });
            }
            parser.parse(pending.entrySet().stream().map(entry -> entry.getValue().input().apply(
                    (error, deadline) -> {
                        try {
                            complete(entry.getKey(), entry.getValue(), error, deadline);
                        } finally {
                            close(entry.getValue());
                            settled.add(entry.getKey());
                        }
                    })).toList());
        } catch (InterruptedException stopped) {
            pending.keySet().stream().filter(claim -> !settled.contains(claim)).forEach(claim ->
                    execute(claim, () -> { throw stopped; }));
            Thread.currentThread().interrupt();
        } finally {
            pending.forEach((claim, item) -> { if (!settled.contains(claim)) close(item); });
        }
    }

    private void complete(ClaimedJob claim, AtomicParse.Pending item, Exception error, long deadline) {
        execute(claim, () -> {
            if (error instanceof IOException io) throw io;
            if (error instanceof InterruptedException interrupted) throw interrupted;
            if (error instanceof RuntimeException failure) throw failure;
            item.publish().run(deadline);
        });
    }

    private void execute(ClaimedJob claim, JobExecution.Action action) {
        try {
            execution.run(claim, action);
        } catch (RuntimeException failure) {
            LOG.error("Could not record parse outcome for {}", claim.jobId(), failure);
        }
    }

    private void close(AtomicParse.Pending item) {
        try {
            item.close();
        } catch (IOException | RuntimeException error) {
            LOG.warn("Could not close parse staging directory", error);
        }
    }

    private AtomicParse.Pending prepare(JobItem item, String actor) throws IOException {
        var input = json.read(item.input(), Input.class);
        if (!PIPELINE.equals(input.pipelineVersion())) {
            throw new PaperConflict("PARSE_PIPELINE_UNVERSIONED", "此解析任务来自旧流程，请使用新流程重试");
        }
        Profile profile = new Profile(input.parserFingerprint(), input.serviceIdentity());
        return atomic.prepare(item.paperId(), item.fileRevision(), profile, new AtomicParse.Execution(
                () -> execution.fence(item), key -> previous(item, profile, key),
                (key, task) -> checkpoint(item, profile, key, task), result -> finish(item, actor, result),
                () -> { if (jobs.deferParse(item.jobId(), item.sequence()) != 1) throw JobExecution.expired(); }));
    }

    private ParseTask previous(JobItem item, Profile profile, CacheKey key) {
        String value = item.result();
        if (value == null) value = jobs.parseCheckpoint(key.originalSha256(), key.parserFingerprint(), profile.serviceIdentity(),
                item.fileRevision());
        if (value == null) return null;
        var checkpoint = json.read(value, Checkpoint.class);
        if (!key.originalSha256().equals(checkpoint.originalSha256()) || !key.parserFingerprint().equals(checkpoint.parserFingerprint())
                || !profile.serviceIdentity().equals(checkpoint.serviceIdentity())) return null;
        return new ParseTask(checkpoint.taskId(), checkpoint.fileId(), checkpoint.uploaded());
    }

    private void checkpoint(JobItem item, Profile profile, CacheKey key, ParseTask task) {
        var result = new Checkpoint(task.taskId(), task.fileId(), task.uploaded(), key.originalSha256(),
                key.parserFingerprint(), profile.serviceIdentity());
        if (jobs.checkpoint(item.jobId(), item.sequence(), json.write(result)) != 1) throw JobExecution.expired();
    }

    private void finish(JobItem item, String actor, AtomicParse.Result result) {
        var data = json.write(Map.of("parseId", result.parseId(), "cacheHit", result.cacheHit()));
        execution.completed(item, actor, result.skipped()
                ? new Outcome("SKIPPED", "已发布相同的解析产物", data, "ALREADY_PUBLISHED", item.fileRevision())
                : new Outcome("SUCCEEDED", "解析及全文发布已完成", data, null, item.fileRevision()));
        if (!result.skipped()) audit.published(actor, item, jobs.get(item.jobId()).retryOf(), result);
    }

    public record Input(String pipelineVersion, String parserFingerprint, String serviceIdentity) {}
    private record Checkpoint(String taskId, String fileId, boolean uploaded, String originalSha256,
                              String parserFingerprint, String serviceIdentity) {}
}
