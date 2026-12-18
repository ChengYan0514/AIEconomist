package com.paperflow.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class JobRunner implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(JobRunner.class);
    private static final long LEASE_SECONDS = 90;
    private final Map<JobKind, Queue> queues = new EnumMap<>(JobKind.class);
    private final ScheduledExecutorService maintenance = Executors.newScheduledThreadPool(3);
    private final JobStore jobs;
    private final JobWorker worker;
    private final BooleanSupplier parseCapacity;
    private final Supplier<Duration> parseTimeout;
    private final JobAudit audit;
    private final TransactionTemplate transactions;

    public JobRunner(JobStore jobs, JobWorker worker, JobAudit audit, TransactionTemplate transactions,
                     Duration parseTimeout, BooleanSupplier parseCapacity) {
        this(jobs, worker, audit, transactions, () -> parseTimeout, parseCapacity, 1);
    }

    public JobRunner(JobStore jobs, JobWorker worker, JobAudit audit, TransactionTemplate transactions,
                     Supplier<Duration> parseTimeout, BooleanSupplier parseCapacity, int parseInFlight) {
        this.jobs = jobs;
        this.worker = worker;
        this.parseCapacity = parseCapacity;
        this.parseTimeout = parseTimeout;
        this.audit = audit;
        this.transactions = transactions;
        queues.put(JobKind.PARSE, new Queue(parseInFlight, null));
        queues.put(JobKind.METADATA, new Queue(1, Duration.ofMinutes(20)));
        queues.put(JobKind.ORIGINAL_IMPORT, new Queue(16, Duration.ofMinutes(20)));
        queues.put(JobKind.MATCH, new Queue(32, Duration.ofMinutes(5)));
    }

    public void start(long scanMillis, Runnable cleanArchives) {
        queues.forEach((kind, queue) -> {
            queue.thread = new Thread(() -> listen(kind, queue), "paperflow-" + kind.name().toLowerCase(java.util.Locale.ROOT));
            queue.thread.start();
            notify(kind);
        });
        maintenance.scheduleWithFixedDelay(() -> queues.keySet().forEach(this::notify), scanMillis, scanMillis, TimeUnit.MILLISECONDS);
        maintenance.scheduleWithFixedDelay(() -> safe(this::expire), 0, 1000, TimeUnit.MILLISECONDS);
        maintenance.scheduleWithFixedDelay(() -> safe(cleanArchives), scanMillis, scanMillis, TimeUnit.MILLISECONDS);
    }

    public void notify(JobKind kind) {
        Queue queue = queues.get(kind);
        if (queue != null) queue.signal.offer(Boolean.TRUE);
    }

    private void listen(JobKind kind, Queue queue) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                queue.signal.take();
                safe(() -> drain(kind, queue));
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }

    private void drain(JobKind kind, Queue queue) {
        while (!Thread.currentThread().isInterrupted()) {
            if (kind == JobKind.PARSE && !parseCapacity.getAsBoolean()) return;
            Duration budget = kind == JobKind.PARSE ? parseTimeout.get().plusMinutes(5) : queue.deadline;
            long lease = Math.min(LEASE_SECONDS, budget.toSeconds());
            var batch = transactions.execute(status -> jobs.claim(kind, queue.slots, lease));
            if (batch == null || batch.isEmpty()) return;
            execute(kind, batch, OffsetDateTime.now().plus(budget));
            if (batch.size() < queue.slots) return;
        }
    }

    private void execute(JobKind kind, List<ClaimedJob> batch, OffsetDateTime deadline) {
        var heartbeat = maintenance.scheduleWithFixedDelay(() -> safe(() -> {
            for (var item : batch) jobs.renew(item.jobId(), item.sequence(), LEASE_SECONDS, deadline);
        }), 20, 20, TimeUnit.SECONDS);
        try {
            worker.process(kind, batch);
        } finally {
            heartbeat.cancel(false);
        }
    }

    private void expire() {
        transactions.executeWithoutResult(status -> jobs.expireClaims().forEach(claim ->
                audit.executed(claim.username(), claim.item(), "FAILED", "CLAIM_EXPIRED", claim.fileRevision())));
    }

    private void safe(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            if (!Thread.currentThread().isInterrupted()) LOG.error("Job worker operation failed", error);
        }
    }

    @Override
    public void close() {
        queues.values().forEach(queue -> {
            if (queue.thread != null) queue.thread.interrupt();
        });
        maintenance.shutdownNow();
    }

    private static final class Queue {
        final ArrayBlockingQueue<Boolean> signal = new ArrayBlockingQueue<>(1);
        final int slots;
        final Duration deadline;
        Thread thread;

        Queue(int slots, Duration deadline) {
            this.slots = slots;
            this.deadline = deadline;
        }
    }
}
