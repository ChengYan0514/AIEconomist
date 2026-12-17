package com.paperflow.openalex;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperConflict;
import com.paperflow.paper.model.PaperNotFound;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public final class OpenAlexService {
    private final OpenAlexStore catalog;
    private final PaperService papers;
    private final TransactionTemplate transactions;
    private final String schema;
    private final AuditLog audit;
    private final OpenAlexImport importer;
    private final OpenAlexCandidates candidates;
    private final TransactionTemplate matchRead;
    private final int poolSize;

    public OpenAlexService(OpenAlexStore catalog, PaperService papers, TransactionTemplate transactions, String schema,
                           AuditLog audit, int poolSize) {
        this.catalog = catalog;
        this.papers = papers;
        this.transactions = transactions;
        this.schema = schema;
        this.audit = audit;
        this.poolSize = poolSize;
        this.importer = new OpenAlexImport(catalog, schema, transactions);
        this.candidates = new OpenAlexCandidates(catalog);
        this.matchRead = new TransactionTemplate(transactions.getTransactionManager());
        matchRead.setReadOnly(true);
        matchRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        matchRead.setTimeout(30);
    }

    public List<Source> sources(String q) {
        String term = q == null ? "" : q.strip();
        if (term.length() > 200) throw new IllegalArgumentException("搜索词最多 200 个字符");
        return catalog.sources(schema, term);
    }

    public long importWorks(String source, Integer from, Integer to, Runnable checkClaim, Runnable fence) {
        papers.validateSource(source);
        if (poolSize < 2) throw new IllegalStateException("OpenAlex 导入需要至少两个数据库连接");
        return importer.scan(source, from, to, checkClaim, fence);
    }

    public Map<String, MatchPlan> plan(Map<String, Long> versions) {
        return matchRead.execute(status -> {
            var batch = catalog.matchPapers(schema, versions.keySet().toArray(String[]::new));
            var eligible = batch.stream().filter(paper -> !paper.archived() && paper.matchedWorkId() == null
                    && Objects.equals(paper.version(), versions.get(paper.paperId()))).toList();
            var proposals = candidates.find(eligible);
            var result = new HashMap<String, MatchPlan>();
            for (var paper : batch) {
                result.put(paper.paperId(), new MatchPlan(paper, proposals.get(paper.paperId())));
            }
            return result;
        });
    }

    public MatchResult match(MatchPlan plan, Long expectedVersion, Runnable checkClaim, Consumer<MatchResult> afterMatch) {
        if (plan == null) throw new PaperNotFound();
        var paper = plan.paper;
        if (paper.archived()) throw new PaperConflict("PAPER_ARCHIVED", "请先恢复已归档的论文");
        if (paper.matchedWorkId() != null) return new MatchResult("已有关联", List.of(), false, null);
        if (!Objects.equals(paper.version(), expectedVersion)) {
            throw new PaperConflict("PAPER_CHANGED", "论文已更新，请刷新后重试");
        }
        List<Work> proposals = plan.selection.requireValid();
        if (proposals.isEmpty()) return new MatchResult("未找到匹配的 OpenAlex 作品", proposals, false, null);
        var source = new Source(paper.sourceId(), paper.sourceName());
        if (proposals.size() > 1) return new MatchResult("找到多个候选，请确认关联", proposals, false, source);
        try {
            var matched = new MatchResult("匹配成功", proposals, true, source);
            bind(paper.paperId(), expectedVersion, proposals.get(0).workId(), false, checkClaim, result -> afterMatch.accept(matched));
            return matched;
        } catch (PaperConflict conflict) {
            if (!"WORK_ALREADY_BOUND".equals(conflict.code())) throw conflict;
            return new MatchResult("候选作品已有论文关联", List.of(), false, null);
        }
    }

    public Paper confirm(String id, long expectedVersion, String workId, String actor) {
        return bind(id, expectedVersion, workId, true, () -> {}, updated ->
                audit.record(actor, "PAPER_MATCH_CONFIRM", "PAPER", id, AuditOutcome.SUCCEEDED,
                        Map.of("workId", updated.matchedWorkId(), "version", updated.version())));
    }

    private void requireCandidate(Paper paper, String workId) {
        if (workId != null && paper.sourceId() != null) {
            catalog.lockSource(paper.sourceId());
            var current = new MatchPaper(paper.paperId(), paper.sourceId(), paper.sourceName(), paper.year(), paper.title(),
                    paper.authors(), paper.doi(), paper.version(), paper.archived(), paper.matchedWorkId());
            var latest = candidates.find(List.of(current)).get(paper.paperId()).requireValid();
            if (latest.stream().anyMatch(work -> work.workId().equals(workId))) return;
        }
        throw new PaperConflict("CANDIDATE_MISSING", "候选已变化，请重新匹配");
    }

    private Paper bind(String id, long version, String workId, boolean confirmCandidate, Runnable checkClaim, Consumer<Paper> afterBind) {
        try {
            return transactions.execute(status -> {
                checkClaim.run();
                var current = papers.lock(id, version);
                current.requireActive();
                if (confirmCandidate) requireCandidate(current, workId);
                if (current.matchedWorkId() != null && !current.matchedWorkId().equals(workId)) throw owned();
                if (catalog.bind(id, workId) != 1) throw new PaperNotFound();
                Paper updated = papers.get(id);
                afterBind.accept(updated);
                return updated;
            });
        } catch (DuplicateKeyException error) {
            throw owned();
        }
    }

    private static PaperConflict owned() {
        return new PaperConflict("WORK_ALREADY_BOUND", "该作品已有论文关联");
    }

    public static final class MatchPlan {
        private final MatchPaper paper;
        private final OpenAlexCandidates.Selection selection;

        private MatchPlan(MatchPaper paper, OpenAlexCandidates.Selection selection) {
            this.paper = paper;
            this.selection = selection;
        }
    }

    public record MatchResult(String message, List<Work> candidates, boolean matched, Source candidateSource) {}
}
