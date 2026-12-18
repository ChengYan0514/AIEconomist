package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobKind;
import com.paperflow.job.ClaimedJob;
import com.paperflow.job.JobStore;
import com.paperflow.job.JobJson;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.time.OffsetDateTime;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class VectorJobWorker implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(VectorJobWorker.class);
    private final VectorStore store;
    private final JobStore jobs;
    private final JobJson json;
    private final TransactionTemplate transactions;
    private final VectorOptions options;
    private final ServiceSettingsService settings;
    private final VectorPipeline pipeline;
    private final VectorSyncService sync;
    private final VectorCleanup cleanup;
    private final VectorCommit commit;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(2);
    private final ArrayBlockingQueue<Boolean> vectorize = new ArrayBlockingQueue<>(1);
    private final ArrayBlockingQueue<Boolean> reconcile = new ArrayBlockingQueue<>(1);

    public VectorJobWorker(VectorStore store, JobStore jobs, JobJson json, TransactionTemplate transactions,
                           VectorOptions options, ServiceSettingsService settings, VectorPipeline pipeline,
                           VectorSyncService sync, VectorCleanup cleanup) {
        this.store = store;
        this.jobs = jobs;
        this.json = json;
        this.transactions = transactions;
        this.options = options;
        this.settings = settings;
        this.pipeline = pipeline;
        this.sync = sync;
        this.cleanup = cleanup;
        this.commit = new VectorCommit(store, json, options.collection(), options.cleanupGraceSeconds());
    }

    public void start(long delay) {
        workers.execute(() -> listen(false, vectorize));
        workers.execute(() -> listen(true, reconcile));
        scheduler.scheduleWithFixedDelay(() -> {
            request(JobKind.VECTORIZE);
            request(JobKind.VECTOR_SYNC);
        }, 0, delay, TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(() -> {
            safe(this::expire);
            safe(cleanup::request);
        }, 0, 60, TimeUnit.SECONDS);
    }

    public void request(JobKind kind) {
        if (kind == JobKind.VECTORIZE) vectorize.offer(Boolean.TRUE);
        if (kind == JobKind.VECTOR_SYNC) reconcile.offer(Boolean.TRUE);
    }

    private void listen(boolean sync, ArrayBlockingQueue<Boolean> queue) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                queue.take();
                safe(() -> {
                    while (!Thread.currentThread().isInterrupted() && tick(sync)) {
                        // A full claim may have left more work in the queue.
                    }
                });
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean tick(boolean reconcile) {
        long generation = pipeline.generation();
        var config = settings.current().vector();
        if (!config.enabled()) return false;
        int limit = reconcile ? 1 : options.claimBatchSize();
        var batch = transactions.execute(status -> claim(reconcile, limit));
        if (batch == null || batch.isEmpty()) return false;
        execute(reconcile, batch, config, () -> generation == pipeline.generation() && config.equals(settings.current().vector()));
        return batch.size() == limit;
    }

    private List<JobItem> claim(boolean reconcile, int limit) {
        var claimed = store.claim(reconcile ? "VECTOR_SYNC" : "VECTORIZE", limit, options.collection())
                .stream().map(ClaimedJob::item).toList();
        if (!reconcile && !claimed.isEmpty()) store.registerWrites(VectorCommit.keys(json, claimed));
        return claimed;
    }

    private void execute(boolean reconcile, List<JobItem> batch, VectorConfig config, BooleanSupplier current) {
        var deadline = OffsetDateTime.now().plusHours(1).plus(options.timeout());
        var heartbeat = scheduler.scheduleAtFixedRate(() -> {
            for (var item : batch) safe(() -> jobs.renew(item.jobId(), item.sequence(), 180, deadline));
        }, 45, 45, TimeUnit.SECONDS);
        try {
            if (reconcile) {
                var item = batch.get(0);
                var totals = sync.run(item);
                finish(batch, List.of(VectorCommit.outcome(item, "SUCCEEDED", "存量向量对账已完成", totals)));
            } else {
                transactions.executeWithoutResult(status -> vectorize(batch, config, current));
            }
        } catch (RuntimeException failure) {
            var cause = failure instanceof CompletionException ? failure.getCause() : failure;
            if (!(cause instanceof VectorException)) LOG.error("Vector job batch failed", failure);
            String code = cause instanceof VectorException error ? error.code() : "EXECUTION_FAILED";
            String message = cause instanceof VectorException ? cause.getMessage() : "执行失败，可查看服务日志或重试";
            finish(batch, batch.stream().map(item -> VectorCommit.failed(item, code, message)).toList());
        } finally {
            heartbeat.cancel(false);
            if (!reconcile) cleanup.request();
        }
    }

    private void vectorize(List<JobItem> batch, VectorConfig config, BooleanSupplier current) {
        var reserved = new HashSet<>(store.lockWrites(VectorCommit.keys(json, batch)));
        var result = pipeline.run(batch, reserved, config, current);
        commit.complete(result, config, current);
    }

    private void finish(List<JobItem> batch, List<VectorCommit.Outcome> outcomes) {
        transactions.executeWithoutResult(status -> {
            var active = store.lockClaims(VectorCommit.keys(json, batch));
            var allowed = outcomes.stream().filter(outcome -> active.stream().anyMatch(item ->
                    item.jobId().equals(outcome.jobId()) && item.sequence() == outcome.sequence())).toList();
            commit.finish(allowed);
        });
    }

    private void expire() {
        transactions.executeWithoutResult(status -> {
            var items = store.expire();
            if (!items.isEmpty()) commit.audit(items.stream()
                    .map(item -> VectorCommit.failed(item, "CLAIM_EXPIRED", item.message())).toList());
        });
    }

    private void safe(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            LOG.error("Vector worker tick failed", error);
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
        scheduler.shutdownNow();
    }
}
