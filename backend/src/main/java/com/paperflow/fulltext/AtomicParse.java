package com.paperflow.fulltext;

import com.paperflow.fulltext.ParseArtifact.CacheKey;
import com.paperflow.fulltext.PdfParser.Profile;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperConflict;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

public final class AtomicParse {
    private final PaperService papers;
    private final FullTextStore text;
    private final PdfParser parser;
    private final ParsedContent content;
    private final ParseStorage storage;
    private final ParseCache cache;
    private final ParsePublication publication;
    private final TransactionTemplate transactions;

    public AtomicParse(PaperService papers, FullTextStore text, PdfParser parser, ParsedContent content, ParseStorage storage,
                       ParseCache cache, ParsePublication publication, TransactionTemplate transactions) {
        this.papers = papers;
        this.text = text;
        this.parser = parser;
        this.content = content;
        this.storage = storage;
        this.cache = cache;
        this.publication = publication;
        this.transactions = transactions;
    }

    public Pending prepare(String id, long revision, Profile profile, Execution execution) throws IOException {
        if (!profile.equals(parser.profile())) throw new PaperConflict("PARSER_CHANGED", "解析配置已变化，请重试");
        long started = System.nanoTime();
        Paper paper = papers.get(id);
        requireOriginal(paper, revision);
        var key = new CacheKey(originalHash(paper), profile.parserFingerprint());
        UUID source = text.cachedArtifact(key);
        if (source == null) {
            var lease = cache.tryAcquire(key);
            if (lease != null) return stage(paper, key, profile, lease, started, execution);
            source = text.cachedArtifact(key);
        }
        if (source == null) execution.deferred().run();
        else reuse(paper, key, source, execution);
        return null;
    }

    private Pending stage(Paper paper, CacheKey key, Profile profile, ParseCache.Lease lease, long started,
                          Execution execution) throws IOException {
        try {
            var previous = execution.previous().apply(key);
            var draft = storage.stage(paper, key);
            Consumer<ParseTask> remember = task -> transactions.executeWithoutResult(status -> {
                execution.fence().run();
                lease.fence();
                execution.checkpoint().accept(key, task);
            });
            return new Pending(draft, lease, completion -> new PdfParser.Input(paper, draft.artifact(), profile,
                    previous, started, remember, completion), deadline -> {
                var blocks = content.read(draft.artifact());
                var sealed = draft.seal(blocks);
                commit(paper, key, sealed, blocks, null, lease, execution, deadline);
            });
        } catch (IOException | RuntimeException error) {
            lease.close();
            throw error;
        }
    }

    private void reuse(Paper paper, CacheKey key, UUID id, Execution execution) throws IOException {
        ParseArtifact source = text.artifact(id);
        if (source == null || !key.equals(source.key())) throw corrupt();
        var blocks = verified(source);
        if (matchesPublished(paper, source)) {
            transactions.executeWithoutResult(status -> {
                fence(paper, key, execution);
                execution.finished().accept(new Result(paper.publishedParseId(), true, true));
            });
            return;
        }
        try (var draft = storage.stage(paper, key)) {
            var sealed = draft.copy(source, blocks);
            commit(paper, key, sealed, blocks, id, null, execution, 0);
        }
    }

    private boolean matchesPublished(Paper paper, ParseArtifact source) {
        var publishedId = paper.publishedParseId();
        if (publishedId == null) return false;
        if (publishedId.equals(source.parseId())) return true;
        var published = text.artifact(publishedId);
        if (published == null || !paper.paperId().equals(published.paperId()) || paper.revision() != published.fileRevision()
                || !source.key().equals(published.key()) || !source.manifestSha256().equals(published.manifestSha256())) return false;
        verified(published);
        return true;
    }

    private List<ContentBlock> verified(ParseArtifact artifact) {
        try {
            var blocks = text.storedBlocks(artifact.parseId());
            storage.verify(artifact, blocks);
            return blocks;
        } catch (IOException error) {
            var conflict = corrupt();
            conflict.initCause(error);
            throw conflict;
        }
    }

    private void commit(Paper paper, CacheKey key, ParseArtifact artifact, List<ContentBlock> blocks, UUID copyFrom,
                        ParseCache.Lease lease, Execution execution, long deadline) {
        transactions.executeWithoutResult(status -> {
            fence(paper, key, execution);
            if (lease != null) lease.fence();
            requireTime(deadline);
            publication.publish(artifact, blocks, copyFrom, false);
            if (lease != null) lease.complete(artifact.parseId());
            execution.finished().accept(new Result(artifact.parseId(), copyFrom != null, false));
            requireTime(deadline);
        });
    }

    private static void requireTime(long deadline) {
        if (deadline != 0 && deadline - System.nanoTime() <= 0) {
            throw new PaperConflict("PARSE_DEADLINE", "解析已超过整篇截止时间，可重试以继续查询");
        }
    }

    private void fence(Paper paper, CacheKey key, Execution execution) {
        publication.lock(paper).requireActive();
        ParsePublication.require(key.originalSha256().equals(text.originalSha256(paper.paperId())));
        execution.fence().run();
    }

    private String originalHash(Paper paper) throws IOException {
        String known = text.originalSha256(paper.paperId());
        String actual = storage.originalSha256(paper);
        if (known == null) {
            if (text.backfillSha256(paper.paperId(), paper.revision(), paper.originalPath(), actual) == 1) return actual;
            Paper current = papers.get(paper.paperId());
            requireOriginal(current, paper.revision());
            ParsePublication.require(Objects.equals(current.originalPath(), paper.originalPath()));
            known = text.originalSha256(paper.paperId());
        }
        if (!actual.equals(known)) throw new PaperConflict("ORIGINAL_HASH_MISMATCH", "原件与已登记的 SHA-256 不一致");
        return known;
    }

    private void requireOriginal(Paper paper, long revision) throws IOException {
        paper.requireActive();
        if (paper.revision() != revision) throw new PaperConflict("ORIGINAL_CHANGED", "原件已更换，请重新提交处理");
        if (!"PDF".equals(paper.originalType())) throw new IllegalArgumentException("此原件格式暂不支持解析");
        storage.verifyOriginal(paper);
    }

    private static PaperConflict corrupt() {
        return new PaperConflict("PARSE_CACHE_CORRUPT", "解析缓存完整性校验失败，请恢复可核验的产物");
    }

    public record Execution(Runnable fence, Function<CacheKey, ParseTask> previous, BiConsumer<CacheKey, ParseTask> checkpoint,
                            Consumer<Result> finished, Runnable deferred) {}
    public record Pending(ParseStorage.Draft draft, ParseCache.Lease lease,
                          Function<PdfParser.Completion, PdfParser.Input> input, Publish publish) implements AutoCloseable {
        @Override public void close() throws IOException {
            try (lease) {
                draft.close();
            }
        }
    }
    @FunctionalInterface public interface Publish {
        void run(long deadline) throws IOException;
    }
    public record Result(UUID parseId, boolean cacheHit, boolean skipped) {}
}
