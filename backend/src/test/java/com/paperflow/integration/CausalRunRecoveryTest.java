package com.paperflow.integration;

import com.paperflow.causal.extraction.CausalBatchRunner;
import com.paperflow.causal.extraction.CausalBatchStore;
import com.paperflow.adapters.web.CausalEventHub;
import com.paperflow.causal.extraction.CausalExtractionModels.RunEvent;
import com.paperflow.causal.model.RunStatus;
import com.paperflow.main.Paperflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@SpringBootTest(classes = Paperflow.class, properties = "paperflow.causal.enabled=true")
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalRunRecoveryTest {
    private static WorkspaceFixture fixture;
    @Autowired CausalBatchRunner runner;
    @SpyBean CausalBatchStore store;
    @Autowired JdbcTemplate jdbc;
    @SpyBean CausalEventHub events;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void close() { if (fixture != null) fixture.close(); }

    @Test
    void sendsPublicationEventsAfterEachCommitWithoutHoldingLocks() {
        var run = queued("W-EVENTS", "AUTO_PUBLISH");
        List<String> observed = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            RunEvent event = call.getArgument(0);
            if (run.equals(event.runId())) {
                boolean active = TransactionSynchronizationManager.isActualTransactionActive();
                observed.add(event.status() + ":" + store.findRun(run).status() + ":" + active);
            }
            return null;
        }).when(events).publish(any());
        runner.dispatch(store.findRun(run).batchId(), "admin");
        await().atMost(Duration.ofSeconds(10)).until(() -> observed.contains("SUCCEEDED:SUCCEEDED:false"));
        assertThat(observed).containsSubsequence("PUBLISHING:PUBLISHING:false", "SUCCEEDED:SUCCEEDED:false");
    }

    @Test
    void startupResumesQueuedRunsAndLateFailureCannotReplaceReview() {
        var run = queued("W-RESUME", "MANUAL_REVIEW");
        runner.reconcileOnStartup();
        await().atMost(Duration.ofSeconds(5)).until(() -> store.findRun(run).status() == RunStatus.PENDING_REVIEW);
        store.markFailed(run, "INTERRUPTED", "late failure", "{}");
        assertThat(store.findRun(run).status()).isEqualTo(RunStatus.PENDING_REVIEW);
    }

    @Test
    void aSupersededPublisherCannotCommitOrReleaseTheNewIntent() {
        var run = queued("W-REPLACED", "AUTO_PUBLISH");
        doAnswer(call -> {
            RunEvent event = call.getArgument(0);
            if (run.equals(event.runId()) && "PUBLISHING".equals(event.status())) {
                jdbc.update("UPDATE v2_causal_run SET publication_hash = 'newHash' WHERE run_id = ?", run);
            }
            return null;
        }).when(events).publish(any());
        runner.dispatch(store.findRun(run).batchId(), "admin");
        UUID batch = store.findRun(run).batchId();
        verify(store, timeout(5000).atLeastOnce()).finalizeBatchIfComplete(batch);
        assertThat(store.findRun(run).status()).isEqualTo(RunStatus.PUBLISHING);
        assertThat(store.publicationIntent(run).payloadHash()).isEqualTo("newHash");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM causal_publication_receipt WHERE publication_id = ?",
                Long.class, run.toString())).isZero();
    }

    private UUID queued(String work, String policy) {
        String paper = PublishedCausalPaperFixture.seed(jdbc, work, work);
        UUID run = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        jdbc.update("INSERT INTO v2_causal_batch (batch_id, ingestion_mode, review_policy) VALUES (?, 'RAW', ?)",
                batch, policy);
        jdbc.update("""
                INSERT INTO v2_causal_run (run_id, batch_id, paper_id, source_id, work_id, status)
                VALUES (?, ?, ?, 'S123', ?, 'QUEUED')
                """, run, batch, paper, work);
        return run;
    }
}
