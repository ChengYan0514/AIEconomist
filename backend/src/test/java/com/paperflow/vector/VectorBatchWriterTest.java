package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobKind;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class VectorBatchWriterTest {
    @Test
    void assignsOrdinalsBeforeConcurrentCompletionAndRetriesOnlyTheIdenticalUpsert() throws Exception {
        var index = mock(VectorIndex.class);
        var options = new VectorOptions("fixture", 4, 1, 2, 1, 2, 1, 2200, 300, Duration.ofSeconds(1), 200, 1048576);
        var slow = new CountDownLatch(1);
        var order = new CopyOnWriteArrayList<List<VectorIndex.Row>>();
        var tries = new AtomicInteger();
        doAnswer(call -> {
            List<VectorIndex.Row> rows = call.getArgument(0);
            order.add(rows);
            if (rows.get(0).text().equals("quick")) {
                if (tries.getAndIncrement() == 0) throw new VectorException("MILVUS_UNAVAILABLE", "timeout", true, false);
                slow.countDown();
            }
            return null;
        }).when(index).upsert(anyList());
        VectorEmbedding embedding = (config, inputs) -> {
            if (inputs.equals(List.of("slow"))) waitFor(slow);
            return List.of(new float[]{1});
        };
        var work = work();
        try (var writer = new VectorBatchWriter(index, embedding, options); var chunks = work.chunks) {
            writer.write(List.of(work).iterator(), new VectorConfig(true, "http://localhost", "fixture", 2048, ""), () -> true);
        }
        assertThat(order).hasSize(3);
        assertThat(order.get(0)).isSameAs(order.get(1));
        assertThat(order.stream().map(rows -> rows.get(0).chunk_id()))
                .containsExactly("p:v3:abcdefgh:000001", "p:v3:abcdefgh:000001", "p:v3:abcdefgh:000000");
        assertThat(order.get(0).get(0).block_seq()).containsExactly(3, 7);
    }

    @Test
    void drainsAnInFlightWriteAfterAnotherBatchFailsUnexpectedly() throws Exception {
        var index = mock(VectorIndex.class);
        var options = new VectorOptions("fixture", 4, 1, 2, 1, 2, 1, 2200, 300, Duration.ofSeconds(1), 200, 1048576);
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failing = new CountDownLatch(1);
        doAnswer(call -> {
            writing.countDown();
            waitFor(release);
            return null;
        }).when(index).upsert(anyList());
        VectorEmbedding embedding = (config, inputs) -> {
            if (inputs.equals(List.of("slow"))) {
                waitFor(writing);
                failing.countDown();
                throw new IllegalStateException("unexpected failure");
            }
            return List.of(new float[]{1});
        };
        var work = work();
        try (var writer = new VectorBatchWriter(index, embedding, options); var chunks = work.chunks) {
            var completed = CompletableFuture.runAsync(() -> writer.write(List.of(work).iterator(),
                    new VectorConfig(true, "http://localhost", "fixture", 2048, ""), () -> true));
            try {
                assertThat(failing.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(completed).isNotDone();
            } finally {
                release.countDown();
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> completed.get(3, TimeUnit.SECONDS))
                    .hasRootCauseMessage("unexpected failure");
        }
    }

    private static VectorPipeline.Work work() {
        var item = new JobItem(UUID.randomUUID(), JobKind.VECTORIZE, 1, "p", "p", null, null, "{}", "RUNNING", null, "{}");
        var paper = new PaperSnapshot("p", false, "S1", 2024, "", 1, null, true, null, 1, "hash", 0,
                null, null, null, 0, null, null, null, null, null);
        var work = new VectorPipeline.Work(item, paper);
        work.prefix = "p:v3:abcdefgh:";
        work.chunks = new VectorChunkBuffer(1); // Exercise the spilled iteration path.
        work.chunks.add(new TextChunker.Chunk("abstract", "slow", 0, 1));
        work.chunks.add(new TextChunker.Chunk("abstract", "quick", 3, 7));
        return work;
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
