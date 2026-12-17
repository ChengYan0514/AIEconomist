package com.paperflow.job;

import com.paperflow.job.JobExecution.Outcome;
import com.paperflow.openalex.OpenAlexService;
import com.paperflow.original.ImportRow;
import com.paperflow.original.OriginalArchive;
import com.paperflow.original.OriginalImports;
import com.paperflow.paper.model.DuplicatePaper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.paperflow.job.JobExecution.expired;

public final class JobWorker {
    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
    private final JobStore jobs;
    private final JobJson json;
    private final OriginalImports originals;
    private final ParseJobs parsing;
    private final OpenAlexService openAlex;
    private final JobExecution execution;

    public JobWorker(JobStore jobs, JobJson json, OriginalImports originals, ParseJobs parsing, OpenAlexService openAlex,
                     TransactionTemplate transactions, JobAudit audit) {
        this.jobs = jobs;
        this.json = json;
        this.originals = originals;
        this.parsing = parsing;
        this.openAlex = openAlex;
        this.execution = new JobExecution(jobs, transactions, audit);
    }

    void process(JobKind kind, List<ClaimedJob> batch) {
        if (kind == JobKind.ORIGINAL_IMPORT) {
            importOriginals(batch);
            return;
        }
        if (kind == JobKind.MATCH) {
            matchBatch(batch);
            return;
        }
        if (kind == JobKind.PARSE) {
            batch.forEach(parsing::run);
            return;
        }
        for (var claim : batch) {
            var item = claim.item();
            execution.run(claim, () -> execute(item, claim.username(), () -> execution.check(item)));
        }
    }

    private void matchBatch(List<ClaimedJob> batch) {
        Map<String, OpenAlexService.MatchPlan> plan;
        try {
            var versions = new LinkedHashMap<String, Long>();
            batch.forEach(claim -> versions.put(claim.paperId(), claim.recordVersion()));
            plan = openAlex.plan(versions);
        } catch (RuntimeException error) {
            batch.forEach(claim -> execution.run(claim, () -> { throw error; }));
            return;
        }
        for (var claim : batch) {
            var item = claim.item();
            execution.run(claim, () -> match(item, claim.username(), plan.get(item.paperId())));
        }
    }

    private void importOriginals(List<ClaimedJob> batch) {
        var archives = new LinkedHashMap<String, List<ClaimedJob>>();
        for (var claim : batch) {
            try {
                String archive = json.read(claim.input(), ImportRow.class).archive();
                archives.computeIfAbsent(archive, key -> new ArrayList<>()).add(claim);
            } catch (RuntimeException error) {
                execution.run(claim, () -> { throw error; });
            }
        }
        archives.forEach(this::importArchive);
    }

    private void importArchive(String archive, List<ClaimedJob> batch) {
        if (batch.stream().allMatch(claim -> confirmedDuplicate(claim) != null)) {
            batch.forEach(claim -> execution.run(claim, () -> skipOriginal(claim.item(), claim.username(), confirmedDuplicate(claim))));
            return;
        }
        try (var zip = originals.open(archive)) {
            for (var claim : batch) {
                execution.run(claim, () -> importOriginal(claim, zip));
            }
        } catch (IOException | RuntimeException error) {
            log.warn("Cannot open or close original archive {}", archive, error);
            batch.forEach(claim -> execution.run(claim, () -> {
                String duplicate = confirmedDuplicate(claim);
                if (duplicate == null) throw error;
                skipOriginal(claim.item(), claim.username(), duplicate);
            }));
        }
    }

    private String confirmedDuplicate(ClaimedJob claim) {
        var result = json.tree(claim.result());
        return result == null ? null : result.path(ImportRow.CONFIRMED_DUPLICATE).asText(null);
    }

    private void execute(JobItem item, String actor, Runnable claim) throws IOException, InterruptedException {
        switch (item.kind()) {
            case ORIGINAL_IMPORT -> throw new IllegalStateException("Original imports require an archive batch");
            case PARSE, PUBLISH -> throw new IllegalStateException("Atomic parsing requires the parse worker");
            case MATCH -> throw new IllegalStateException("Matching requires a candidate batch");
            case VECTORIZE, VECTOR_SYNC -> throw new IllegalStateException("Vector jobs require the vector worker");
            case METADATA -> {
                JobRequest request = json.read(item.input(), JobRequest.class);
                long imported = openAlex.importWorks(request.sourceId(), request.yearFrom(), request.yearTo(),
                        claim, () -> execution.fence(item));
                execution.completed(item, actor, new Outcome("SUCCEEDED", "已导入 " + imported + " 条作品元数据",
                        json.write(Map.of("imported", imported)), null, null));
            }
        }
    }

    private void importOriginal(ClaimedJob claim, OriginalArchive.Open zip) throws IOException {
        var item = claim.item();
        String actor = claim.username();
        String registered = confirmedDuplicate(claim);
        if (registered != null) {
            skipOriginal(item, actor, registered);
            return;
        }
        try {
            originals.apply(zip, json.read(item.input(), ImportRow.class), paper ->
                    execution.completed(item, actor, new Outcome("SUCCEEDED", "原件已登记",
                            json.write(Map.of("paperId", paper.paperId())), null, paper.revision())));
        } catch (DuplicatePaper duplicate) {
            skipOriginal(item, actor, duplicate.paperId());
        }
    }

    private void skipOriginal(JobItem item, String actor, String paperId) {
        execution.completed(item.withPaperId(paperId), actor, new Outcome("SKIPPED", "论文已存在",
                json.write(Map.of("paperId", paperId)), "DUPLICATE_PAPER", null));
    }

    private void match(JobItem item, String actor, OpenAlexService.MatchPlan plan) {
        var result = openAlex.match(plan, item.recordVersion(), () -> execution.check(item), matched ->
                execution.completed(item, actor, new Outcome("SUCCEEDED", matched.message(), json.write(matched), null, null)));
        if (!result.matched()) {
            execution.completed(item, actor, new Outcome("SKIPPED", result.message(), json.write(result), null, null));
        }
    }

}
