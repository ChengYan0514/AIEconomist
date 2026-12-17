package com.paperflow.integration;

import com.paperflow.job.JobAudit;
import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobKind;
import com.paperflow.job.JobRunner;
import com.paperflow.job.JobStore;
import com.paperflow.job.JobWorker;
import com.paperflow.job.JobRequest;
import com.paperflow.main.Paperflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = Paperflow.class)
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class JobSchedulingTest {
    private static WorkspaceFixture fixture;
    @Autowired JobStore jobs;
    @Autowired JobRunner runner;
    @Autowired JobWorker worker;
    @Autowired JobAudit audit;
    @Autowired JobJson json;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @BeforeEach void isolateClaims() { runner.close(); }

    @Test
    void claimsFreeSlotsInOrderWithoutWaitingForAnotherExecutorTransaction() throws Exception {
        UUID parse = queued(JobKind.PARSE, List.of("first", "second", "third"), "{}");
        queued(JobKind.PUBLISH, List.of("first"), "{}");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> tx.execute(status -> {
                var batch = jobs.claim(JobKind.PARSE, 1, 90);
                locked.countDown();
                waitFor(release);
                return batch;
            }));
            waitFor(locked);
            var second = workers.submit(() -> tx.execute(status -> jobs.claim(JobKind.PARSE, 2, 90)));
            assertThat(second.get(4, TimeUnit.SECONDS)).extracting(row -> row.sequence()).containsExactly(2, 3);
            var historical = tx.execute(status -> jobs.claim(JobKind.PUBLISH, 1, 90));
            assertThat(historical).isEmpty();
            release.countDown();
            var claimed = first.get(4, TimeUnit.SECONDS).get(0);
            assertThat(claimed.jobId()).isEqualTo(parse);
            assertThat(claimed.sequence()).isEqualTo(1);
            assertThat(claimed.username()).isEqualTo("integration");
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void fallbackPicksUpACommitThatDidNotNotifyTheExecutor() throws Exception {
        try (var fallback = new JobRunner(jobs, worker, audit, tx, Duration.ofSeconds(5), () -> true)) {
            fallback.start(50, () -> {});
            // Wait for empty startup scans before inserting directly through the persistence port.
            Thread.sleep(150);
            String input = json.write(new JobRequest(JobKind.METADATA, null, "S123", 2024, 2024));
            UUID id = queued(JobKind.METADATA, List.of("S123"), input);
            for (int attempt = 0; attempt < 100; attempt++) {
                if (jobs.get(id).succeeded() == 1) return;
                Thread.sleep(30);
            }
            assertThat(jobs.get(id).succeeded()).isEqualTo(1);
        }
    }

    @Test
    void rejectsACompletionBlockedUntilAfterTheLeaseExpires() throws Exception {
        UUID id = queued(JobKind.PARSE, List.of("late-commit"), "{}");
        tx.execute(status -> jobs.claim(JobKind.PARSE, 1, 90));
        jdbc.update("UPDATE v2_job_item SET claim_until = clock_timestamp() + interval '2 seconds' WHERE job_id = ?", id);
        var workers = Executors.newSingleThreadExecutor();
        try (var connection = jdbc.getDataSource().getConnection();
             var lock = connection.prepareStatement("SELECT 1 FROM v2_job_item WHERE job_id = ? FOR UPDATE")) {
            connection.setAutoCommit(false);
            lock.setObject(1, id);
            lock.executeQuery().close();
            var started = new CountDownLatch(1);
            var result = workers.submit(() -> tx.execute(status -> {
                started.countDown();
                return jobs.finish(id, 1, "late-commit", "SUCCEEDED", null, null);
            }));
            waitFor(started);
            Thread.sleep(2200);
            connection.commit();
            assertThat(result.get(4, TimeUnit.SECONDS)).isZero();
        } finally {
            workers.shutdownNow();
        }
        assertThat(jobs.checkpoint(id, 1, "{}")).isZero();
        var expired = tx.execute(status -> jobs.expireClaims());
        assertThat(expired).anyMatch(claim -> claim.jobId().equals(id));
        assertThat(jobs.get(id).canRetry()).isTrue();
    }

    private UUID queued(JobKind kind, List<String> papers, String input) {
        return tx.execute(status -> {
            UUID id = UUID.randomUUID();
            jobs.create(id, kind, "integration", "{}", null);
            var items = new java.util.ArrayList<JobItem>();
            for (var paper : papers) {
                items.add(new JobItem(id, kind, items.size() + 1, paper, paper, null, null, input, "QUEUED", null, null));
            }
            jobs.addItems(items);
            return id;
        });
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            assertThat(latch.await(4, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
