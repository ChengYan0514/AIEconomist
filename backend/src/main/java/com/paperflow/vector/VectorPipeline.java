package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

public final class VectorPipeline implements AutoCloseable {
    static final class Work {
        final JobItem item;
        final PaperSnapshot paper;
        TextChunker.Result chunks;
        String prefix;
        volatile VectorException error;
        volatile boolean wrote;
        boolean skipped;

        Work(JobItem item, PaperSnapshot paper) {
            this.item = item;
            this.paper = paper;
        }
    }

    private final VectorStore store;
    private final VectorBatchWriter writer;
    private final VectorOptions options;
    private final VectorCompatibility compatibility;
    private final TextChunker chunker;
    private final JobJson json;
    private final ExecutorService cpu = Executors.newFixedThreadPool(4);

    public VectorPipeline(VectorStore store, VectorIndex index, VectorEmbedding embedding, VectorOptions options,
                          VectorCompatibility compatibility, JobJson json) {
        this.store = store;
        this.writer = new VectorBatchWriter(index, embedding, options);
        this.options = options;
        this.compatibility = compatibility;
        this.json = json;
        this.chunker = new TextChunker(options.targetChars(), options.overlapChars());
    }

    List<Work> run(List<JobItem> items, VectorConfig config, BooleanSupplier configurationCurrent) {
        var ids = items.stream().map(JobItem::paperId).toArray(String[]::new);
        var blocks = new HashMap<String, List<TextChunker.Block>>();
        var papers = new HashMap<String, PaperSnapshot>();
        store.snapshots(ids).forEach(paper -> papers.put(paper.paperId(), paper));
        if (config.enabled()) loadBlocks(papers, blocks);
        var tasks = items.stream().map(item -> CompletableFuture.supplyAsync(
                () -> prepare(item, papers.get(item.paperId()), blocks.get(item.paperId()), config), cpu)).toList();
        var work = tasks.stream().map(CompletableFuture::join).toList();
        var ready = work.stream().filter(paper -> paper.error == null && !paper.skipped).toList();
        if (ready.isEmpty()) return work;
        try {
            VectorBatchWriter.requireCurrent(configurationCurrent);
            compatibility.require(config);
            writer.write(ready, config, configurationCurrent);
        } catch (VectorException error) {
            ready.forEach(paper -> paper.error = error);
        }
        return work;
    }

    private void loadBlocks(Map<String, PaperSnapshot> papers, Map<String, List<TextChunker.Block>> blocks) {
        var parseIds = papers.values().stream().filter(PaperSnapshot::eligible).map(PaperSnapshot::publishedParseId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        var legacyIds = papers.values().stream().filter(p -> p.eligible() && p.publishedParseId() == null)
                .map(PaperSnapshot::paperId).toArray(String[]::new);
        if (!parseIds.isEmpty()) store.publishedBlocks(parseIds).forEach(row -> add(blocks, row));
        if (legacyIds.length > 0) store.legacyBlocks(legacyIds).forEach(row -> add(blocks, row));
    }

    private static void add(Map<String, List<TextChunker.Block>> blocks, com.paperflow.vector.model.VectorRows.BlockRow row) {
        blocks.computeIfAbsent(row.paperId(), ignored -> new ArrayList<>())
                .add(new TextChunker.Block(row.sequence(), row.type(), row.text()));
    }

    private Work prepare(JobItem item, PaperSnapshot paper, List<TextChunker.Block> blocks, VectorConfig config) {
        var work = new Work(item, paper);
        try {
            if (!config.enabled()) throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭");
            if (paper == null || !paper.eligible()) throw new VectorException("PREREQUISITE_MISSING", "请先发布全文并确保论文未归档");
            if (bytes(paper.paperId()) > 64) throw new VectorException("PAPER_ID_TOO_LONG", "论文 ID 超过 64 UTF-8 字节");
            boolean force = json.tree(item.input()).path("force").asBoolean();
            if (!force && paper.sameSnapshot(options.collection()) && "LEGACY".equals(paper.vectorSource())) {
                work.skipped = true;
                return work;
            }
            work.chunks = chunker.chunk(blocks == null ? List.of() : blocks);
            if (work.chunks.chunks().isEmpty()) throw new VectorException("EMPTY_FULL_TEXT", "已发布全文没有可向量化的切片");
            if (work.chunks.chunks().size() > 1_000_000 || bytes(paper.sourceId()) > 128 || bytes(PaperMetadata.doi(paper.doi())) > 512) {
                throw new VectorException("VECTOR_FIELD_TOO_LONG", "论文元数据或切片数超过集合字段上限");
            }
            work.skipped = !force && paper.sameSnapshot(options.collection()) && config.model().equals(paper.modelName())
                    && work.chunks.contentHash().equals(paper.contentHash());
            work.prefix = json.tree(item.result()).path("pendingPrefix").asText();
            if (work.prefix.equals(paper.chunkPrefix()) || (paper.cleanupTargets() != null
                    && json.tree(paper.cleanupTargets()).has(options.collection() + ":" + work.prefix))) {
                throw new VectorException("VECTOR_PREFIX_CONFLICT", "切片前缀已被使用，请重试");
            }
        } catch (VectorException error) {
            work.error = error;
        } catch (IllegalArgumentException error) {
            work.error = new VectorException("INVALID_VECTOR_INPUT", error.getMessage());
        }
        return work;
    }

    private static int bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override public void close() {
        cpu.shutdownNow();
        writer.close();
    }
}
