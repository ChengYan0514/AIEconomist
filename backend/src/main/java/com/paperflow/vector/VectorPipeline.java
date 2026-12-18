package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobItemKey;
import com.paperflow.job.JobJson;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.BlockTarget;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.Set;
import java.util.function.BooleanSupplier;

public final class VectorPipeline implements AutoCloseable {
    static final class Work {
        final JobItem item;
        final PaperSnapshot paper;
        VectorChunkBuffer chunks;
        String contentHash;
        int chunkCount;
        String prefix;
        volatile VectorException error;
        volatile boolean wrote;
        volatile boolean ambiguousWrite;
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
    private final ExecutorService network = Executors.newSingleThreadExecutor();

    public VectorPipeline(VectorStore store, VectorIndex index, VectorEmbedding embedding, VectorOptions options,
                          VectorCompatibility compatibility, JobJson json) {
        this.store = store;
        this.writer = new VectorBatchWriter(index, embedding, options);
        this.options = options;
        this.compatibility = compatibility;
        this.json = json;
        this.chunker = new TextChunker(options.targetChars(), options.overlapChars());
    }

    long generation() { return compatibility.generation(); }

    List<Work> run(List<JobItem> items, Set<JobItemKey> reserved, VectorConfig config, BooleanSupplier current) {
        var ids = items.stream().map(JobItem::paperId).toArray(String[]::new);
        var papers = new HashMap<String, PaperSnapshot>();
        store.snapshots(ids).forEach(paper -> papers.put(paper.paperId(), paper));
        var work = items.stream().map(item -> qualify(item, papers.get(item.paperId()), reserved, config)).toList();
        var ready = work.stream().filter(paper -> paper.error == null && !paper.skipped).toList();
        if (ready.isEmpty()) return work;
        try {
            writeAsPrepared(ready, config, current);
        } catch (VectorException error) {
            ready.stream().filter(paper -> paper.error == null && !paper.skipped).forEach(paper -> paper.error = error);
        } finally {
            ready.stream().filter(paper -> paper.chunks != null).forEach(paper -> paper.chunks.close());
        }
        return work;
    }

    private Work qualify(JobItem item, PaperSnapshot paper, Set<JobItemKey> reserved, VectorConfig config) {
        var work = new Work(item, paper);
        try {
            if (!config.enabled()) throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭");
            if (paper == null || !paper.eligible()) throw new VectorException("PREREQUISITE_MISSING", "请先发布全文并确保论文未归档");
            if (bytes(paper.paperId()) > 64) throw new VectorException("PAPER_ID_TOO_LONG", "论文 ID 超过 64 UTF-8 字节");
            if (!reserved.contains(new JobItemKey(item.jobId(), item.sequence()))) {
                throw new VectorException("CLAIM_EXPIRED", "向量任务执行时间已到期");
            }
            work.skipped = !forced(item) && paper.sameSnapshot(options.collection()) && "LEGACY".equals(paper.vectorSource());
        } catch (VectorException error) {
            work.error = error;
        }
        return work;
    }

    private void writeAsPrepared(List<Work> ready, VectorConfig config, BooleanSupplier current) {
        // One handoff per claimed paper. The chunk buffers share the prefetch byte budget.
        var queue = new ArrayBlockingQueue<Optional<Work>>(ready.size() + 1);
        var stopped = new AtomicBoolean();
        BooleanSupplier writable = () -> !stopped.get() && current.getAsBoolean();
        var writing = CompletableFuture.runAsync(() -> consume(queue, config, writable), network);
        try {
            prefetch(ready, config, work -> queue.add(Optional.of(work)));
        } catch (RuntimeException | Error failure) {
            stopped.set(true);
            throw failure;
        } finally {
            queue.add(Optional.empty());
            writing.handle((result, error) -> null).join();
        }
        try {
            writing.join();
        } catch (CompletionException error) {
            if (error.getCause() instanceof VectorException failure) throw failure;
            throw error;
        }
    }

    private void consume(ArrayBlockingQueue<Optional<Work>> queue, VectorConfig config, BooleanSupplier current) {
        var prepared = Stream.generate(() -> take(queue)).takeWhile(Optional::isPresent).map(Optional::orElseThrow).iterator();
        if (!prepared.hasNext()) return;
        VectorBatchWriter.requireCurrent(current);
        compatibility.require(config);
        writer.write(prepared, config, current);
    }

    private static Optional<Work> take(ArrayBlockingQueue<Optional<Work>> queue) {
        try {
            return queue.take();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new VectorException("VECTOR_EXECUTION_INTERRUPTED", "向量任务执行中断");
        }
    }

    private void prefetch(List<Work> ready, VectorConfig config, Consumer<Work> prepared) {
        var targets = ready.stream().map(work -> new BlockTarget(work.paper.paperId(), work.paper.publishedParseId())).toList();
        var pending = new HashMap<String, Work>();
        ready.forEach(work -> pending.put(work.paper.paperId(), work));
        int memoryPerPaper = options.bufferBytes() / ready.size();
        try (var reader = store.blocks(VectorCommit.rows(json, targets))) {
            var source = new OrderedBlocks(reader);
            while (source.paperId() != null) {
                String paper = source.paperId();
                var blocks = source.forPaper(paper);
                var work = pending.remove(paper);
                prepare(work, blocks, config, memoryPerPaper);
                blocks.forEachRemaining(ignored -> {});
                if (work.error == null && !work.skipped) prepared.accept(work);
            }
        }
        for (var missing : pending.values()) prepare(missing, List.<TextChunker.Block>of().iterator(), config, memoryPerPaper);
    }

    private void prepare(Work work, Iterator<TextChunker.Block> blocks, VectorConfig config, int memoryPerPaper) {
        var paper = work.paper;
        try {
            work.chunks = new VectorChunkBuffer(memoryPerPaper);
            work.contentHash = chunker.chunk(blocks, work.chunks::add);
            work.chunkCount = work.chunks.size();
            if (work.chunkCount == 0) throw new VectorException("EMPTY_FULL_TEXT", "已发布全文没有可向量化的切片");
            if (bytes(paper.sourceId()) > 128 || bytes(PaperMetadata.doi(paper.doi())) > 512) {
                throw new VectorException("VECTOR_FIELD_TOO_LONG", "论文元数据或切片数超过集合字段上限");
            }
            work.skipped = !forced(work.item) && paper.sameSnapshot(options.collection()) && config.model().equals(paper.modelName())
                    && work.contentHash.equals(paper.contentHash());
            work.prefix = json.tree(work.item.result()).path("pendingPrefix").asText();
            if (work.prefix.equals(paper.chunkPrefix()) || (paper.cleanupTargets() != null
                    && json.tree(paper.cleanupTargets()).has(options.collection() + ":" + work.prefix))) {
                throw new VectorException("VECTOR_PREFIX_CONFLICT", "切片前缀已被使用，请重试");
            }
        } catch (VectorException error) {
            work.error = error;
        } catch (IllegalArgumentException error) {
            work.error = new VectorException("INVALID_VECTOR_INPUT", error.getMessage());
        }
    }

    private boolean forced(JobItem item) { return json.tree(item.input()).path("force").asBoolean(); }

    private static int bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    @Override public void close() {
        network.shutdown();
        writer.close();
    }
}
