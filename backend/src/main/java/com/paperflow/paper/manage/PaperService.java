package com.paperflow.paper.manage;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.paper.model.*;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public final class PaperService {
    private final PaperStore papers;
    private final OriginalStorage files;
    private final TransactionTemplate transactions;
    private final TransactionTemplate exportTransactions;
    private final String openalexSchema;
    private final AuditLog audit;

    public PaperService(PaperStore papers, OriginalStorage files, TransactionTemplate transactions, String openalexSchema, AuditLog audit) {
        this.papers = papers;
        this.files = files;
        this.transactions = transactions;
        this.exportTransactions = new TransactionTemplate(transactions.getTransactionManager());
        this.exportTransactions.setReadOnly(true);
        this.openalexSchema = openalexSchema;
        this.audit = audit;
    }

    public Paper get(String id) {
        Paper paper = papers.get(openalexSchema, id);
        if (paper == null) throw new PaperNotFound();
        return paper;
    }

    public List<Paper> list(PaperFilter filter, long offset, int limit) {
        return papers.list(openalexSchema, filter, offset, limit);
    }

    public long count(PaperFilter filter) {
        return papers.count(filter);
    }

    public Map<PaperStatus, Long> statusCounts() {
        var counts = new EnumMap<PaperStatus, Long>(PaperStatus.class);
        for (var status : PaperStatus.values()) counts.put(status, 0L);
        papers.activeStatusCounts().forEach(row -> counts.put(row.status(), row.total()));
        return counts;
    }

    public long export(PaperFilter filter, Consumer<PaperCsvRow> output) {
        return exportTransactions.execute(status -> papers.export(openalexSchema, filter, output));
    }

    public List<PaperJobTarget> jobTargets(List<String> ids, String sourceId, Integer from, Integer to, int limit, String kind) {
        return papers.jobTargets(ids.toArray(String[]::new), sourceId, from, to, limit, kind);
    }

    public Map<PaperMetadata, String> duplicates(List<PaperMetadata> input) {
        if (input.isEmpty()) return Map.of();
        var ranges = input.stream().map(row -> new PaperStore.SourceYear(row.sourceId(), row.year())).distinct().toList();
        var ids = input.stream().distinct().collect(java.util.stream.Collectors.toMap(row -> row, PaperMetadata::paperId));
        var byIdentity = new HashMap<String, String>();
        var registered = new HashSet<String>();
        for (var row : papers.identities(ranges, ids.values().stream().distinct().toArray(String[]::new))) {
            registered.add(row.paperId());
            if (row.year() != null) byIdentity.putIfAbsent(
                    PaperMetadata.identity(row.sourceId(), row.year(), row.title(), row.authors()), row.paperId());
        }
        var duplicates = new HashMap<PaperMetadata, String>();
        ids.forEach((row, id) -> {
            String existing = registered.contains(id) ? id : byIdentity.get(
                    PaperMetadata.identity(row.sourceId(), row.year(), row.title(), row.authors()));
            if (existing != null) duplicates.put(row, existing);
        });
        return duplicates;
    }

    public void validateSource(String sourceId) {
        if (!papers.sourceExists(openalexSchema, sourceId)) {
            throw new IllegalArgumentException("OpenAlex 中找不到来源 " + sourceId);
        }
    }

    public String duplicate(PaperMetadata metadata) {
        if (papers.get(openalexSchema, metadata.paperId()) != null) return metadata.paperId();
        String identity = PaperMetadata.identity(metadata.sourceId(), metadata.year(), metadata.title(), metadata.authors());
        return papers.atSourceYear(metadata.sourceId(), metadata.year()).stream()
                .filter(row -> identity.equals(PaperMetadata.identity(metadata.sourceId(), metadata.year(), row.title(), row.authors())))
                .map(PaperStore.IdentityRow::paperId).findFirst().orElse(null);
    }

    public Paper create(PaperMetadata metadata, InputStream document, String actor) throws IOException {
        return create(metadata, document, "PDF", paper -> record(actor, "PAPER_IMPORT", paper.paperId(),
                Map.of("version", paper.version(), "revision", paper.revision())));
    }

    public Paper create(PaperMetadata metadata, InputStream document, String type, Consumer<Paper> afterCreate) throws IOException {
        validateSource(metadata.sourceId());
        String id = metadata.paperId();
        String existing = duplicate(metadata);
        if (existing != null) throw new DuplicatePaper(existing);
        StoredOriginal stored = files.save(document, id, type);
        try {
            return transactions.execute(status -> {
                if (papers.add(id, metadata, stored) != 1) throw new DuplicatePaper(id);
                Paper created = get(id);
                afterCreate.accept(created);
                return created;
            });
        } catch (RuntimeException error) {
            files.discardNewFile(stored.path());
            throw error;
        }
    }

    public Paper replace(String id, long version, InputStream document, String actor) throws IOException {
        get(id).requireCurrent(version);
        StoredOriginal stored = files.save(document, id, "PDF");
        try {
            return transactions.execute(status -> {
                Paper current = lock(id, version);
                current.requireActive();
                papers.replace(id, stored);
                Paper replaced = get(id);
                record(actor, "PAPER_REPLACE", id, Map.of("previousRevision", current.revision(),
                        "revision", replaced.revision(), "version", replaced.version()));
                return replaced;
            });
        } catch (RuntimeException error) {
            files.discardNewFile(stored.path());
            throw error;
        }
    }

    public Paper edit(String id, long version, PaperMetadata metadata, String actor) {
        validateSource(metadata.sourceId());
        return transactions.execute(status -> {
            Paper current = lock(id, version);
            current.requireActive();
            papers.edit(id, metadata);
            Paper edited = get(id);
            record(actor, "PAPER_EDIT", id, Map.of("version", edited.version(), "changedFields", changedFields(current, edited)));
            return edited;
        });
    }

    public Paper archive(String id, long version, String actor) {
        return changeArchive(id, version, true, actor, current -> {});
    }

    public Paper restore(String id, long version, String actor, Consumer<Paper> beforeRestore) {
        return changeArchive(id, version, false, actor, beforeRestore);
    }

    private Paper changeArchive(String id, long version, boolean archived, String actor, Consumer<Paper> beforeChange) {
        return transactions.execute(status -> {
            Paper current = lock(id, version);
            if (current.archived() == archived) return current;
            beforeChange.accept(current);
            if (papers.archive(id, archived) != 1) throw new PaperConflict("PAPER_CHANGED", "论文已更新，请刷新后重试");
            Paper updated = get(id);
            record(actor, archived ? "PAPER_ARCHIVE" : "PAPER_RESTORE", id, Map.of("version", updated.version()));
            return updated;
        });
    }

    public Paper lock(String id, long expectedVersion) {
        Paper before = get(id);
        before.requireCurrent(expectedVersion);
        papers.lock(id);
        Paper after = get(id);
        after.requireCurrent(expectedVersion);
        return after;
    }

    public Paper lockCurrent(String id) {
        Paper before = get(id);
        return lock(id, before.version());
    }

    private void record(String actor, String action, String id, Map<String, Object> summary) {
        audit.record(actor, action, "PAPER", id, AuditOutcome.SUCCEEDED, summary);
    }

    private List<String> changedFields(Paper before, Paper after) {
        var changed = new ArrayList<String>();
        if (!Objects.equals(before.sourceId(), after.sourceId())) changed.add("sourceId");
        if (!Objects.equals(before.year(), after.year())) changed.add("year");
        if (!Objects.equals(before.title(), after.title())) changed.add("title");
        if (!Objects.equals(before.authors(), after.authors())) changed.add("authors");
        if (!Objects.equals(before.doi(), after.doi())) changed.add("doi");
        if (!Objects.equals(before.url(), after.url())) changed.add("url");
        if (!Objects.equals(before.provider(), after.provider())) changed.add("provider");
        return changed;
    }
}
