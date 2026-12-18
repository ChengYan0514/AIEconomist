package com.paperflow.original;

import com.paperflow.job.*;
import com.paperflow.job.JobExecution.Outcome;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.DuplicatePaper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class OriginalImportHandler implements JobHandler {
    private static final Logger log = LoggerFactory.getLogger(OriginalImportHandler.class);
    private final OriginalArchive archive;
    private final PaperService papers;
    private final JobJson json;
    private final JobExecution execution;

    public OriginalImportHandler(OriginalArchive archive, PaperService papers, JobJson json, JobExecution execution) {
        this.archive = archive;
        this.papers = papers;
        this.json = json;
        this.execution = execution;
    }

    @Override
    public void run(List<ClaimedJob> batch) {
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
        try (var zip = this.archive.open(archive)) {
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

    private void importOriginal(ClaimedJob claim, OriginalArchive.Open zip) throws IOException {
        var item = claim.item();
        String actor = claim.username();
        String registered = confirmedDuplicate(claim);
        if (registered != null) {
            skipOriginal(item, actor, registered);
            return;
        }
        try {
            var row = json.read(item.input(), ImportRow.class);
            zip.read(row, input -> papers.create(row.metadata(), input, row.type(), paper ->
                    execution.completed(item, actor, new Outcome("SUCCEEDED", "原件已登记",
                            json.write(Map.of("paperId", paper.paperId())), null, paper.revision()))));
        } catch (DuplicatePaper duplicate) {
            skipOriginal(item, actor, duplicate.paperId());
        }
    }

    private void skipOriginal(JobItem item, String actor, String paperId) {
        execution.completed(item.withPaperId(paperId), actor, new Outcome("SKIPPED", "论文已存在",
                json.write(Map.of("paperId", paperId)), "DUPLICATE_PAPER", null));
    }
}
