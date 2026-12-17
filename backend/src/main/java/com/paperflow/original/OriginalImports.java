package com.paperflow.original;

import com.paperflow.job.*;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public final class OriginalImports {
    private static final Logger LOG = LoggerFactory.getLogger(OriginalImports.class);
    public static final String PREFLIGHT_PATH = "preflightPath";

    private final OriginalArchive archive;
    private final JobService jobs;
    private final JobJson json;
    private final PaperService papers;

    public OriginalImports(OriginalArchive archive, JobService jobs, JobJson json, PaperService papers) {
        this.archive = archive;
        this.jobs = jobs;
        this.json = json;
        this.papers = papers;
    }

    public JobSummary preflight(String username, String filename, InputStream content) throws IOException {
        UUID id = UUID.randomUUID();
        var rows = archive.preflight(id, content);
        List<JobItem> items;
        try {
            items = review(id, rows);
        } catch (RuntimeException error) {
            archive.discard(id);
            throw error;
        }
        return jobs.preflight(id, username, filename == null ? "batch.zip" : filename, items);
    }

    private List<JobItem> review(UUID id, List<OriginalArchive.Row> rows) {
        var items = new ArrayList<JobItem>(rows.size());
        var seen = new HashSet<String>();
        var sourceErrors = sourceErrors(rows);
        var duplicates = papers.duplicates(rows.stream().filter(row -> row.error() == null)
                .map(OriginalArchive.Row::metadata).filter(row -> !sourceErrors.containsKey(row.sourceId())).toList());
        for (var row : rows) items.add(item(id, row, seen, sourceErrors, duplicates));
        return items;
    }

    public JobSummary confirm(UUID id, String username) {
        return jobs.confirm(id, username, this::confirmationDuplicates);
    }

    public OriginalArchive.Open open(String id) throws IOException {
        return archive.open(id);
    }

    public void apply(OriginalArchive.Open zip, ImportRow row, Consumer<Paper> afterCreate) throws IOException {
        zip.read(row, input -> papers.create(row.metadata(), input, row.type(), afterCreate));
    }

    public void cleanup() {
        try {
            for (UUID archiveId : archive.archives()) {
                // Any future retry copies an existing eligible reference. Neither a terminal
                // success nor a preflight error can create a fresh reference.
                switch (jobs.archiveStatus(archiveId)) {
                    case "UNREFERENCED" -> archive.discard(archiveId);
                    case "UNKNOWN" -> LOG.warn("Cannot verify ownership of original archive {}", archiveId);
                    default -> { }
                }
            }
        } catch (IOException error) {
            LOG.warn("Cannot scan original import archives", error);
        }
    }

    private Map<Integer, String> confirmationDuplicates(List<JobItem> items) {
        var metadata = new HashMap<Integer, PaperMetadata>();
        items.forEach(item -> metadata.put(item.sequence(), json.read(item.input(), ImportRow.class).metadata()));
        var existing = papers.duplicates(List.copyOf(metadata.values()));
        var duplicates = new HashMap<Integer, String>();
        metadata.forEach((sequence, row) -> {
            if (existing.containsKey(row)) duplicates.put(sequence, existing.get(row));
        });
        return duplicates;
    }

    private Map<String, String> sourceErrors(List<OriginalArchive.Row> rows) {
        var errors = new HashMap<String, String>();
        rows.stream().filter(row -> row.error() == null).map(row -> row.metadata().sourceId()).distinct().forEach(source -> {
            try {
                papers.validateSource(source);
            } catch (IllegalArgumentException error) {
                errors.put(source, error.getMessage());
            }
        });
        return errors;
    }

    private JobItem item(UUID id, OriginalArchive.Row row, HashSet<String> seen, Map<String, String> sourceErrors,
                         Map<PaperMetadata, String> duplicates) {
        String title = row.title() == null || row.title().isBlank() ? "第 " + row.sequence() + " 行" : row.title();
        if (row.error() != null) return row(id, row, title, null, "{}", "FAILED", row.error(), null);
        var metadata = row.metadata();
        String error = sourceErrors.get(metadata.sourceId());
        if (error != null) return row(id, row, title, null, "{}", "FAILED", error, null);
        String duplicate = duplicates.get(metadata);
        if (duplicate != null) return row(id, row, title, duplicate, "{}", "SKIPPED", "论文已存在", duplicate);
        String paperId = metadata.paperId();
        if (!seen.add(paperId)) return row(id, row, title, null, "{}", "SKIPPED", "与包内其他行重复", null);
        String input = json.write(new ImportRow(id.toString(), row.file(), row.type(), metadata));
        return row(id, row, title, paperId, input, "READY", null, null);
    }

    private JobItem row(UUID id, OriginalArchive.Row row, String title, String paperId, String input,
                        String state, String message, String existing) {
        var result = new HashMap<String, String>();
        if (existing != null) result.put("paperId", existing);
        String path = row.file();
        if ("{}".equals(input) && path != null && !path.isBlank()) {
            // PostgreSQL JSONB cannot store NUL. Keep invalid paths readable in the review.
            result.put(PREFLIGHT_PATH, path.replace("\0", "\\0"));
        }
        return new JobItem(id, JobKind.ORIGINAL_IMPORT, row.sequence(), title, paperId, null, null, input, state,
                message, result.isEmpty() ? null : json.write(result));
    }
}
