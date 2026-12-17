package com.paperflow.job;

import com.paperflow.original.ImportRow;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.manage.PaperJobTarget;
import com.paperflow.paper.model.PaperNotFound;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class JobService {
    public static final int MAX_TARGETS = 10000;
    private final JobStore jobs;
    private final PaperService papers;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final JobAudit audit;
    private final JobNotifications notifications;
    private final ParseJobs parsing;

    public JobService(JobStore jobs, PaperService papers, JobJson json, TransactionTemplate transactions, JobAudit audit,
                      JobNotifications notifications, ParseJobs parsing) {
        this.jobs = jobs;
        this.papers = papers;
        this.json = json;
        this.transactions = transactions;
        this.audit = audit;
        this.notifications = notifications;
        this.parsing = parsing;
    }

    public JobSummary start(JobRequest request, String username) {
        return transactions.execute(status -> {
            UUID id = UUID.randomUUID();
            List<JobItem> inputs = prepare(id, request);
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

    public JobSummary confirm(UUID id, String username, Function<List<JobItem>, Map<Integer, String>> duplicates) {
        return transactions.execute(status -> {
            JobSummary job = get(id);
            if (job.kind() != JobKind.ORIGINAL_IMPORT) throw new JobConflict("此任务无需确认");
            if (job.confirmedAt() != null) return job;
            if (job.ready() == 0) throw new JobConflict("没有通过预检的记录");
            if (jobs.confirm(id) != 1) return get(id);
            var ready = jobs.items(id, "READY", 3000, 0);
            var existing = duplicates.apply(ready);
            if (!existing.isEmpty() && jobs.markReadyDuplicates(id, ImportRow.CONFIRMED_DUPLICATE, existing) != existing.size()) {
                throw new JobConflict("预检结果已变化");
            }
            if (jobs.queueReady(id) != ready.size()) {
                throw new JobConflict("预检结果已变化");
            }
            return submitted(username, "JOB_SUBMIT", id, List.of());
        });
    }

    public JobSummary retry(UUID previous, String username) {
        return transactions.execute(status -> {
            JobSummary old = get(previous);
            if (old.kind() == JobKind.PUBLISH) throw historicalPublish();
            if (!old.finishedWithFailures()) {
                throw new JobConflict("只有已完成任务的失败项可重试");
            }
            UUID id = UUID.randomUUID();
            jobs.create(id, old.kind(), username, old.scope(), previous);
            if (old.kind() == JobKind.ORIGINAL_IMPORT) jobs.confirm(id);
            var input = old.kind() == JobKind.PARSE ? parsing.input() : null;
            if (jobs.retryFailed(id, previous, input, input == null ? null : json.write(input)) == 0) throw new JobConflict("预检失败项需要修正后重新上传");
            return submitted(username, "JOB_RETRY", id, List.of());
        });
    }

    public static JobConflict historicalPublish() {
        return new JobConflict("历史发布任务不能重试，请使用解析即发布");
    }

    private JobSummary submitted(String actor, String action, UUID id, List<JobItem> inputs) {
        JobSummary job = get(id);
        audit.submitted(actor, action, job);
        inputs.forEach(item -> audit.checked(actor, item));
        if (job.queued() > 0) notifications.afterCommit(job.kind());
        return job;
    }

    public String archiveStatus(UUID archive) {
        return jobs.archiveStatus(archive);
    }

    public JobSummary get(UUID id) {
        JobSummary job = jobs.get(id);
        if (job == null) throw new JobNotFound();
        return job;
    }

    public List<JobSummary> list(JobKind kind, String state, int size, long offset) {
        return jobs.list(kind, state, size, offset);
    }

    public long count(JobKind kind, String state) {
        return jobs.count(kind, state);
    }

    public List<JobItem> items(UUID id, String state, int size, long offset) {
        return jobs.items(id, state, size, offset);
    }

    public long countItems(UUID id, String state) {
        return jobs.countItems(id, state);
    }

    public PaperHistory paperHistory(String paperId, int size, long offset) {
        papers.get(paperId);
        return new PaperHistory(jobs.paperHistory(paperId, size, offset), jobs.countPaperHistory(paperId));
    }

    public record PaperHistory(List<PaperJobRecord> items, long total) {}

    private List<JobItem> prepare(UUID id, JobRequest request) {
        if (request.sourceId() != null) papers.validateSource(request.sourceId());
        if (request.kind() == JobKind.METADATA) {
            return List.of(new JobItem(id, request.kind(), 1, request.sourceId(), null, null, null,
                    json.write(request), "QUEUED", null, null));
        }
        var ids = request.paperIds();
        if (ids.size() > MAX_TARGETS) throw tooManyTargets();
        var targets = papers.jobTargets(ids, request.sourceId(), request.yearFrom(), request.yearTo(),
                MAX_TARGETS + 1, request.kind().name());
        if (targets.size() > MAX_TARGETS) throw tooManyTargets();
        if (ids.isEmpty()) ids = targets.stream().map(PaperJobTarget::paperId).toList();
        var byId = targets.stream().collect(Collectors.toMap(PaperJobTarget::paperId, target -> target));
        var result = new ArrayList<JobItem>(ids.size());
        String parseInput = request.kind() == JobKind.PARSE ? json.write(parsing.input()) : "{}";
        for (String paperId : ids) {
            var paper = byId.get(paperId);
            if (paper == null) throw new PaperNotFound();
            result.add(paperItem(id, request.kind(), result.size() + 1, paper, request.force(), parseInput));
        }
        return result;
    }

    private JobConflict tooManyTargets() {
        return new JobConflict("每次最多处理 10000 篇，请缩小范围");
    }

    private JobItem paperItem(UUID id, JobKind kind, int sequence, PaperJobTarget paper, boolean force, String parseInput) {
        String skip = kind == JobKind.VECTORIZE ? null : skipped(kind, paper);
        String input = parseInput;
        if (kind == JobKind.VECTORIZE) input = json.write(Map.of("force", force));
        return new JobItem(id, kind, sequence, paper.title() == null ? paper.paperId() : paper.title(), paper.paperId(),
                paper.revision(), paper.version(), input, skip == null ? "QUEUED" : "SKIPPED", skip, null);
    }

    private String skipped(JobKind kind, PaperJobTarget paper) {
        if (paper.archived()) return "论文已归档";
        if (kind == JobKind.PARSE && !"PDF".equals(paper.originalType())) return "当前原件格式暂不支持解析";
        if (kind == JobKind.MATCH && paper.matchedWorkId() != null) return "已有关联";
        return null;
    }

    private void addItems(List<JobItem> inputs) {
        for (int start = 0; start < inputs.size(); start += 500) {
            jobs.addItems(inputs.subList(start, Math.min(start + 500, inputs.size())));
        }
    }
}
