package com.paperflow.fulltext;

import com.paperflow.account.Accounts;
import com.paperflow.account.model.Permission;
import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperConflict;
import com.paperflow.paper.model.PaperNotFound;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

public final class ReadyMigration {
    private final PaperService papers;
    private final FullTextStore text;
    private final ParsedContent content;
    private final ParseStorage storage;
    private final ParsePublication publication;
    private final TransactionTemplate transactions;
    private final AuditLog audit;
    private final Accounts accounts;

    public ReadyMigration(PaperService papers, FullTextStore text, ParsedContent content, ParseStorage storage,
                          ParsePublication publication, TransactionTemplate transactions, AuditLog audit, Accounts accounts) {
        this.papers = papers;
        this.text = text;
        this.content = content;
        this.storage = storage;
        this.publication = publication;
        this.transactions = transactions;
        this.audit = audit;
        this.accounts = accounts;
    }

    public void run(String actor, boolean dryRun, List<String> ids, Consumer<Report> output) {
        var account = accounts.access(actor);
        if (account == null || !account.enabled() || !account.permissions().contains(Permission.SYSTEM_MANAGE)) {
            throw new IllegalArgumentException("需要已启用的系统管理员账号");
        }
        UUID operation = UUID.randomUUID();
        if (!ids.isEmpty()) {
            ids.stream().distinct().forEach(id -> output.accept(migrate(actor, operation, dryRun, id)));
            return;
        }
        String after = "";
        for (List<String> page; !(page = text.migrationTargets(after, 100)).isEmpty(); after = page.get(page.size() - 1)) {
            for (String id : page) output.accept(migrate(actor, operation, dryRun, id));
        }
    }

    public Paper restore(String id, long version, String actor) {
        Paper paper = papers.get(id);
        paper.requireCurrent(version);
        if (!paper.archived()) return paper;
        Plan plan;
        try {
            plan = prepare(paper);
        } catch (IOException | IllegalArgumentException error) {
            throw conflict("READY_CONTENT_INVALID", "待迁移全文不可用，论文仍保持归档", error);
        }
        UUID operation = UUID.randomUUID();
        return papers.restore(id, version, actor, current -> {
            publication.lock(paper);
            if (plan == null) return;
            apply(plan);
            record(actor, report(operation, id, paper, plan, "RESTORED", null));
        });
    }

    private Report migrate(String actor, UUID operation, boolean dryRun, String id) {
        Paper paper = null;
        try {
            paper = papers.get(id);
            if (!pending(paper)) return report(operation, id, paper, null, "UNCHANGED", null);
            if (paper.archived()) return report(operation, id, paper, null, "DEFERRED_ARCHIVED", null);
            Plan plan = prepare(paper);
            if (dryRun) return report(operation, id, paper, plan, "WOULD_PUBLISH", null);
            Paper expected = paper;
            return transactions.execute(status -> {
                publication.lock(expected).requireActive();
                if (plan == null) throw new PaperConflict("PARSE_CHANGED", "待迁移产物已变化");
                apply(plan);
                var report = report(operation, id, expected, plan, "PUBLISHED", null);
                record(actor, report);
                return report;
            });
        } catch (PaperNotFound error) {
            return report(operation, id, paper, null, "FAILED", "PAPER_NOT_FOUND");
        } catch (PaperConflict error) {
            return report(operation, id, paper, null, "FAILED", error.code());
        } catch (IOException | IllegalArgumentException error) {
            return report(operation, id, paper, null, "FAILED", "READY_CONTENT_INVALID");
        }
    }

    private boolean pending(Paper paper) {
        return (paper.latestParseId() != null && !Objects.equals(paper.latestParseId(), paper.publishedParseId()))
                || text.legacyReady(paper.paperId());
    }

    private Plan prepare(Paper paper) throws IOException {
        if (!pending(paper)) return null;
        boolean existing = paper.latestParseId() != null && !Objects.equals(paper.latestParseId(), paper.publishedParseId());
        ParseArtifact artifact = existing ? text.artifact(paper.latestParseId()) : legacy(paper);
        if (artifact == null || !paper.paperId().equals(artifact.paperId()) || paper.revision() != artifact.fileRevision()) {
            throw new PaperConflict("PARSE_CHANGED", "产物归属或原件修订不匹配");
        }
        List<ContentBlock> blocks = content.read(artifact);
        storage.validateAssets(artifact, blocks);
        if (artifact.manifestSha256() != null) storage.verify(artifact, blocks);
        var stored = existing ? text.storedBlocks(artifact.parseId()) : List.<ContentBlock>of();
        if (!stored.isEmpty() && !storage.sameBlocks(stored, blocks)) {
            throw new PaperConflict("READY_BLOCKS_MISMATCH", "已有内容块与解析内容不一致，需核查后重跑");
        }
        return new Plan(artifact, blocks, existing, !stored.isEmpty());
    }

    private void apply(Plan plan) {
        if (plan.existing()) {
            var stored = text.storedBlocks(plan.artifact().parseId());
            try {
                if (plan.hasBlocks() ? !storage.sameBlocks(stored, plan.blocks()) : !stored.isEmpty()) {
                    throw new PaperConflict("READY_BLOCKS_MISMATCH", "已有内容块已变化，需核查后重跑");
                }
            } catch (IOException error) {
                throw conflict("READY_BLOCKS_MISMATCH", "无法核验已有内容块", error);
            }
        }
        publication.publish(plan.artifact(), plan.hasBlocks() ? null : plan.blocks(), null, plan.existing());
        ParsePublication.require(text.countStoredBlocks(plan.artifact().parseId()) == plan.blocks().size());
    }

    private ParseArtifact legacy(Paper paper) throws IOException {
        String path = paper.usesLegacyFile() ? text.legacyContent(paper.paperId()) : null;
        if (path == null || Path.of(path).getParent() == null) throw new IOException("历史解析文件缺失");
        return new ParseArtifact(UUID.randomUUID(), paper.paperId(), paper.revision(), true, Path.of(path).getParent().toString(),
                path, null, null, null, null);
    }

    private static Report report(UUID operation, String id, Paper paper, Plan plan, String result, String error) {
        UUID latest = paper == null ? null : paper.latestParseId();
        UUID published = paper == null ? null : paper.publishedParseId();
        UUID target = plan == null || ("WOULD_PUBLISH".equals(result) && !plan.existing()) ? null : plan.artifact().parseId();
        String input = paper == null ? "MISSING" : latest != null && !latest.equals(published)
                ? "REGISTERED_ARTIFACT" : plan != null || (paper.revision() == 0 && published == null && !"UNCHANGED".equals(result))
                ? "LEGACY_CONTENT" : "NONE";
        return new Report(operation, id, paper == null ? null : paper.revision(), latest, published,
                target == null ? latest : target, target == null ? published : target, input,
                plan == null ? null : plan.blocks().size(), result, error);
    }

    private void record(String actor, Report report) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("migrationOperationId", report.operationId());
        fields.put("revision", report.revision());
        fields.put("beforeLatest", report.beforeLatest());
        fields.put("beforePublished", report.beforePublished());
        fields.put("afterLatest", report.afterLatest());
        fields.put("afterPublished", report.afterPublished());
        fields.put("input", report.input());
        fields.put("blockCount", report.blockCount());
        fields.put("result", report.result());
        fields.put("code", report.error());
        fields.values().removeIf(Objects::isNull);
        audit.record(actor, "PAPER_PUBLISH", "PAPER", report.paperId(),
                AuditOutcome.SUCCEEDED, fields);
    }

    private static PaperConflict conflict(String code, String message, Exception cause) {
        var conflict = new PaperConflict(code, message);
        conflict.initCause(cause);
        return conflict;
    }

    private record Plan(ParseArtifact artifact, List<ContentBlock> blocks, boolean existing, boolean hasBlocks) {}
    public record Report(UUID operationId, String paperId, Long revision, UUID beforeLatest, UUID beforePublished,
                         UUID afterLatest, UUID afterPublished, String input, Integer blockCount, String result, String error) {}
}
