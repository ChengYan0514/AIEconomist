package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobItemKey;
import com.paperflow.job.JobJson;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.BlockTarget;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;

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

    List<VectorWork> run(List<JobItem> items, Set<JobItemKey> reserved, VectorConfig config, BooleanSupplier current) {
        var ids = items.stream().map(JobItem::paperId).toArray(String[]::new);
        var papers = new HashMap<String, PaperSnapshot>();
        store.snapshots(ids).forEach(paper -> papers.put(paper.paperId(), paper));
        var work = items.stream().map(item -> VectorWork.qualify(item, papers.get(item.paperId()),
                reserved, config, options.collection(), json)).toList();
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

    private void writeAsPrepared(List<VectorWork> ready, VectorConfig config, BooleanSupplier current) {
        // One handoff per claimed paper. The chunk buffers share the prefetch byte budget.
        var queue = new ArrayBlockingQueue<Optional<VectorWork>>(ready.size() + 1);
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

    private void consume(ArrayBlockingQueue<Optional<VectorWork>> queue, VectorConfig config, BooleanSupplier current) {
        var prepared = Stream.generate(() -> take(queue)).takeWhile(Optional::isPresent).map(Optional::orElseThrow).iterator();
        if (!prepared.hasNext()) return;
        VectorBatchWriter.requireCurrent(current);
        compatibility.require(config);
        writer.write(prepared, config, current);
    }

    private static Optional<VectorWork> take(ArrayBlockingQueue<Optional<VectorWork>> queue) {
        try {
            return queue.take();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new VectorException("VECTOR_EXECUTION_INTERRUPTED", "向量任务执行中断");
        }
    }

    private void prefetch(List<VectorWork> ready, VectorConfig config, Consumer<VectorWork> prepared) {
        var targets = ready.stream().map(work -> new BlockTarget(work.paper.paperId(), work.paper.publishedParseId())).toList();
        var pending = new HashMap<String, VectorWork>();
        ready.forEach(work -> pending.put(work.paper.paperId(), work));
        int memoryPerPaper = options.bufferBytes() / ready.size();
        try (var reader = store.blocks(json.rows(targets))) {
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

    private void prepare(VectorWork work, Iterator<TextChunker.Block> blocks, VectorConfig config, int memoryPerPaper) {
        try {
            work.chunks = new VectorChunkBuffer(memoryPerPaper);
            work.contentHash = chunker.chunk(blocks, work.chunks::add);
            work.chunkCount = work.chunks.size();
            work.validateChunks(config, options.collection(), json);
        } catch (VectorException error) {
            work.error = error;
        } catch (IllegalArgumentException error) {
            work.error = new VectorException("INVALID_VECTOR_INPUT", error.getMessage());
        }
    }

    @Override public void close() {
        network.shutdown();
        writer.close();
    }
}
