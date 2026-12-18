package com.paperflow.integration;

import com.paperflow.main.Paperflow;
import com.paperflow.vector.VectorCleanup;
import com.paperflow.vector.VectorIndex;
import com.paperflow.vector.model.VectorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class VectorPhaseEHttpTest extends VectorWorkspace {
    @Autowired VectorCleanup cleanup;

    @Test
    void batchesLegacyAndPlatformContentInSequenceAndRehashesAnIndexedPlatformPaper() throws Exception {
        String id = "e".repeat(64);
        var parse = publishTestPaper(id, "first block");
        jdbc.update("""
                INSERT INTO v2_content_block (parse_id, sequence, block_type, body, page, attributes)
                VALUES (?, 9, 'text', 'last block', 0, '{}'), (?, 3, 'text', 'middle block', 0, '{}')
                """, parse, parse);
        var rows = new AtomicReference<List<VectorIndex.Row>>();
        doAnswer(call -> { rows.set(call.getArgument(0)); return null; }).when(index).upsert(anyList());
        try {
            await(vectorize(List.of(id, "legacy-001"), false), "SUCCEEDED");
            assertThat(rows.get()).extracting(VectorIndex.Row::text)
                    .containsExactlyInAnyOrder("first block middle block last block", "Existing published text");
            var platform = rows.get().stream().filter(row -> id.equals(row.work_id())).findFirst().orElseThrow();
            assertThat(platform.chunk_id()).matches(id + ":v3:[0-9a-f]{8}:000000");
            assertThat(platform.block_seq()).containsExactly(0, 9);
            await(vectorize(List.of(id), false), "SUCCEEDED");
            verify(index, times(1)).upsert(anyList());
            jdbc.update("UPDATE v2_content_block SET body = 'updated middle block' WHERE parse_id = ? AND sequence = 3", parse);
            await(vectorize(List.of(id), false), "SUCCEEDED");
            assertThat(rows.get()).singleElement().satisfies(row -> {
                assertThat(row.text()).isEqualTo("first block updated middle block last block");
                assertThat(row.chunk_id()).isNotEqualTo(platform.chunk_id());
            });
        } finally {
            deleteTestPaper(id, parse);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void fencesForcePublishAndPersistsFailedCleanup(boolean replaceOriginal) throws Exception {
        await(start(false), "SUCCEEDED");
        String active = prefix(written.get());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = new AtomicReference<String>();
        doAnswer(call -> {
            List<VectorIndex.Row> rows = call.getArgument(0);
            pending.set(prefix(rows.get(0)));
            entered.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(index).upsert(anyList());
        doThrow(new VectorException("MILVUS_UNAVAILABLE", "test cleanup failure")).when(index).delete(anyString(), anyList());
        try {
            var job = start(true);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertForceSubmissionConflicts();
            String expected = replaceOriginal ? active : "legacy-001:v3:ffffffee:";
            changePublishSnapshot(replaceOriginal, expected);
            release.countDown();
            await(job, "FAILED");
            verify(index, timeout(3000)).delete("vector_test", List.of(pending.get()));
            assertThat(storedPrefix()).isEqualTo(expected);
            awaitBackoff(job);
            doNothing().when(index).delete(anyString(), anyList());
            // Make the persisted retry due without waiting for the periodic backoff.
            jdbc.update("UPDATE v2_vector_write_attempt SET retry_at = now() WHERE job_id = ?", UUID.fromString(job));
            cleanup.request();
            verify(index, timeout(3000).times(2)).delete("vector_test", List.of(pending.get()));
            verify(index, never()).delete(anyString(), argThat(prefixes ->
                    prefixes.contains(expected) || prefixes.contains("W009:v3:")));
            assertThat(storedPrefix()).isEqualTo(expected);
        } finally {
            release.countDown();
            jdbc.update("UPDATE v2_paper SET file_revision = 0 WHERE paper_id = 'legacy-001'");
        }
    }

    @Test
    void renewsTheLeaseDuringUpsertAndFencesPublicationIfItThenExpires() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(57, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(index).upsert(anyList());
        try {
            var job = UUID.fromString(start(false));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var shortened = jdbc.queryForObject("""
                    UPDATE v2_job_item SET claim_until = clock_timestamp() + interval '60 seconds'
                    WHERE job_id = ? RETURNING claim_until
                    """, java.time.OffsetDateTime.class, job);
            awaitRenewal(job, shortened);
            jdbc.update("UPDATE v2_job_item SET claim_until = clock_timestamp() - interval '1 second' WHERE job_id = ?", job);
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline && !publishWasFenced(job)) Thread.sleep(25);
            assertThat(publishWasFenced(job)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_paper_vector WHERE state = 'INDEXED'", Integer.class)).isZero();
        } finally {
            release.countDown();
        }
    }

    private void awaitRenewal(UUID job, java.time.OffsetDateTime shortened) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(52);
        while (System.nanoTime() < deadline) {
            var lease = jdbc.queryForObject("SELECT claim_until FROM v2_job_item WHERE job_id = ?",
                    java.time.OffsetDateTime.class, job);
            if (lease != null && lease.isAfter(shortened)) return;
            Thread.sleep(250);
        }
        throw new AssertionError("The in-flight upsert lease was not renewed");
    }

    private boolean publishWasFenced(UUID job) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM v2_vector_write_attempt WHERE job_id = ? AND retry_at IS NOT NULL)
                    OR EXISTS (SELECT 1 FROM v2_job_item WHERE job_id = ? AND state = 'FAILED')
                """, Boolean.class, job, job));
    }

    @org.junit.jupiter.api.AfterEach
    void expireFencedClaims() {
        jdbc.update("""
                UPDATE v2_job_item SET state = 'FAILED', claim_until = NULL, finished_at = clock_timestamp()
                WHERE kind = 'VECTORIZE' AND state = 'RUNNING' AND claim_until <= clock_timestamp()
                """);
    }

    private void assertForceSubmissionConflicts() throws Exception {
        write(post("/api/jobs"), json.valueToTree(Map.of("kind", "VECTORIZE", "paperIds", List.of("legacy-001"),
                "force", true)), 409);
    }

    private String vectorize(List<String> ids, boolean force) throws Exception {
        return write(post("/api/jobs"), json.valueToTree(Map.of("kind", "VECTORIZE", "paperIds", ids, "force", force)),
                202).path("jobId").asText();
    }

    private void changePublishSnapshot(boolean replaceOriginal, String winner) {
        if (replaceOriginal) {
            jdbc.update("UPDATE v2_paper SET file_revision = 1, published_parse_id = NULL WHERE paper_id = 'legacy-001'");
        } else {
            jdbc.update("""
                    UPDATE v2_paper_vector SET vector_version = vector_version + 1, chunk_prefix = ?
                    WHERE paper_id = 'legacy-001'
                    """, winner);
        }
    }

    private String storedPrefix() {
        return jdbc.queryForObject("SELECT chunk_prefix FROM v2_paper_vector WHERE paper_id = 'legacy-001'", String.class);
    }

    private void awaitBackoff(String job) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM v2_vector_write_attempt WHERE job_id = ? AND retry_at > clock_timestamp())
                    """, Boolean.class, UUID.fromString(job)))) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Cleanup retry was not persisted");
    }

    private static String prefix(VectorIndex.Row row) {
        return row.chunk_id().substring(0, row.chunk_id().length() - 6);
    }
}
