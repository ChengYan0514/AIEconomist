package com.paperflow.integration;

import com.paperflow.main.Paperflow;
import com.paperflow.vector.VectorIndex;
import com.paperflow.vector.VectorCleanup;
import com.paperflow.vector.model.VectorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class VectorHttpTest extends VectorWorkspace {
    @Autowired VectorCleanup cleanup;
    @Test
    void writesPublishedVectorsThenHidesStaleAndRemovedChunks() throws Exception {
        String original = start(false);
        assertThat(await(original, "SUCCEEDED").path("succeeded").asInt()).isEqualTo(1);
        assertThat(written.get().chunk_id()).matches("legacy-001:v3:[a-f0-9]{8}:000000");
        assertThat(written.get().text()).isEqualTo("Existing published text");
        assertThat(get("/api/papers/legacy-001/vector").path("dimension").asInt()).isEqualTo(2048);
        var filtered = get("/api/papers?vectorStatus=INDEXED");
        assertThat(filtered.path("total").asInt()).isEqualTo(1);
        assertThat(filtered.path("items").get(0).path("vectorChunkCount").asInt()).isEqualTo(1);
        assertThat(search().path("hits").get(0).path("paperId").asText()).isEqualTo("legacy-001");

        jdbc.update("UPDATE v2_paper SET publication_year = 2023 WHERE paper_id = 'legacy-001'");
        assertThat(get("/api/papers/legacy-001/vector").path("vectorStatus").asText()).isEqualTo("STALE");
        assertThat(get("/api/vector/overview").path("counts").path("STALE").asInt()).isEqualTo(1);
        assertThat(search().path("hits")).isEmpty();
        jdbc.update("UPDATE v2_paper SET publication_year = 2024 WHERE paper_id = 'legacy-001'");
        assertThat(search().path("hits").size()).isEqualTo(1);

        var removed = write(delete("/api/papers/legacy-001/vector"), null, 202);
        assertThat(removed.path("vectorStatus").asText()).isEqualTo("UNINDEXED");
        assertThat(search().path("hits")).isEmpty();
        verify(index, timeout(3000)).delete(eq("vector_test"), argThat(prefixes ->
                prefixes.equals(List.of(written.get().chunk_id().replaceFirst("000000$", "")))));
    }

    @Test
    void failedRecomputeRetainsPublishedVectorAndCanBeRetried() throws Exception {
        await(start(false), "SUCCEEDED");
        var primary = written.get();
        doThrow(new VectorException("MILVUS_UNAVAILABLE", "写入失败")).when(index).upsert(anyList());
        String failed = start(true);
        await(failed, "FAILED");
        var detail = get("/api/papers/legacy-001/vector");
        assertThat(detail.path("vectorStatus").asText()).isEqualTo("INDEXED");
        assertThat(detail.path("lastError").asText()).isEqualTo("写入失败");
        assertThat(search().path("hits").size()).isEqualTo(1);
        assertThat(written.get()).isSameAs(primary);
        doAnswer(call -> {
            List<VectorIndex.Row> rows = call.getArgument(0);
            written.set(rows.get(0));
            return null;
        }).when(index).upsert(anyList());
        var retry = write(post("/api/jobs/" + failed + "/retry"), null, 202);
        await(retry.path("jobId").asText(), "SUCCEEDED");
        assertThat(written.get().chunk_id()).isNotEqualTo(primary.chunk_id());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void removalOrArchiveFencesInFlightUpsertAndOrdinaryJobsKeepMoving(boolean remove) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            List<VectorIndex.Row> rows = call.getArgument(0);
            written.set(rows.get(0));
            started.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(index).upsert(anyList());
        try {
            var vectorJob = start(false);
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            var normal = write(post("/api/jobs"), json.valueToTree(Map.of("kind", "METADATA", "sourceId", "S123")), 202);
            await(normal.path("jobId").asText(), "SUCCEEDED");
            if (remove) {
                write(delete("/api/papers/legacy-001/vector"), null, 202);
            } else {
                long version = get("/api/papers/legacy-001").path("version").asLong();
                write(post("/api/papers/legacy-001/archive").param("version", String.valueOf(version)), null, 200);
            }
            if (remove) {
                cleanup.request();
                verify(index, after(250).never()).delete(anyString(), anyList());
            }
            release.countDown();
            await(vectorJob, "FAILED");
            verify(index, timeout(3000).atLeastOnce()).delete(eq("vector_test"), anyList());
            assertThat(search().path("hits")).isEmpty();
        } finally {
            release.countDown();
        }
    }

    @Test
    void syncClaimsLegacyChunkAndPaperReadAloneCannotSearch() throws Exception {
        var chunk = new VectorIndex.LegacyChunk("W009:v3:000000", "W009", "S123", 2024);
        var release = new CountDownLatch(1);
        when(index.hasWorkIndex()).thenAnswer(call -> {
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return false;
        });
        when(index.byId(anyList())).thenReturn(List.of(chunk));
        when(index.byPrefix(anyList(), anyInt(), isNull())).thenReturn(List.of(chunk));
        var sync = write(post("/api/vector/sync"), null, 202).path("jobId").asText();
        try {
            assertThat(write(post("/api/vector/sync"), null, 202).path("jobId").asText()).isEqualTo(sync);
        } finally {
            release.countDown();
        }
        await(sync, "SUCCEEDED");
        assertThat(get("/api/jobs/" + sync + "/items").path("items").get(0).path("result").path("claimed").asInt()).isEqualTo(1);
        assertThat(get("/api/papers/legacy-001/vector").path("source").asText()).isEqualTo("LEGACY");
        doReturn(List.of(new VectorIndex.Candidate(chunk.id(), chunk.workId(), "abstract", "Historical text", 0, 0, .1)))
                .when(index).search(anyString(), any(), any(), any(), any(), anyInt());
        assertThat(search().path("hits").get(0).path("paperId").asText()).isEqualTo("legacy-001");
        var role = write(post("/api/roles"), json.valueToTree(Map.of("name", "只读书目", "description", "", "permissions", List.of("PAPER_READ"))), 201);
        var reader = http.activate(admin, "vector.reader", "书目读者", role.path("id").asText(), "vector-reader-password");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vector/overview").session(reader)).andExpect(status().isOk());
        mvc.perform(http.write(post("/api/vector/search"), reader, json.createObjectNode().put("query", "test")))
                .andExpect(status().isForbidden());
        clearInvocations(embedding);
        await(start(false), "SUCCEEDED");
        verify(index, never()).upsert(anyList());
        verifyNoInteractions(embedding);
        write(delete("/api/papers/legacy-001/vector"), null, 202);
        assertThat(search().path("hits")).isEmpty();
        verify(index, never()).delete(anyString(), anyList());
    }

    @Test
    void retriesFailedPhysicalCleanupWhileKeepingVectorHidden() throws Exception {
        await(start(false), "SUCCEEDED");
        doThrow(new VectorException("MILVUS_UNAVAILABLE", "删除服务不可用")).when(index).delete(anyString(), anyList());
        write(delete("/api/papers/legacy-001/vector"), null, 202);
        verify(index, timeout(3000).atLeastOnce()).delete(eq("vector_test"), anyList());
        assertThat(get("/api/papers/legacy-001/vector").path("cleanupPending").asBoolean()).isTrue();
        assertThat(search().path("hits")).isEmpty();

        doNothing().when(index).delete(anyString(), anyList());
        cleanup.request();
        for (int i = 0; i < 60; i++) {
            if (!get("/api/papers/legacy-001/vector").path("cleanupPending").asBoolean()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("Physical cleanup was not acknowledged");
    }

    @Test
    void isolatesAnEmbeddingInputFailureFromOtherPapersInTheSameBatch() throws Exception {
        String newPaper = "a".repeat(64);
        var parsed = publishTestPaper(newPaper, "sentinel for invalid model input");
        when(embedding.embed(any(), anyList())).thenAnswer(call -> {
            List<String> text = call.getArgument(1);
            if (text.stream().anyMatch(value -> value.contains("sentinel"))) {
                throw new VectorException("VECTOR_EMBEDDING_UNAVAILABLE", "嵌入输入无效", false, true);
            }
            return text.stream().map(value -> vector()).toList();
        });
        try {
            var job = write(post("/api/jobs"), json.valueToTree(Map.of("kind", "VECTORIZE",
                    "paperIds", List.of(newPaper, "legacy-001"))), 202).path("jobId").asText();
            var result = await(job, "PARTIAL");
            assertThat(result.path("succeeded").asInt()).isEqualTo(1);
            assertThat(result.path("failed").asInt()).isEqualTo(1);
            verify(embedding).embed(any(), argThat(text -> text.size() == 2));
            assertThat(get("/api/papers/" + newPaper + "/vector").path("vectorStatus").asText()).isEqualTo("FAILED");
            assertThat(get("/api/papers/legacy-001/vector").path("vectorStatus").asText()).isEqualTo("INDEXED");
        } finally {
            deleteTestPaper(newPaper, parsed);
        }
    }
}
