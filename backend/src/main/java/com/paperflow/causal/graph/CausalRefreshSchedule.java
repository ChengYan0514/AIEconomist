package com.paperflow.causal.graph;

import com.paperflow.causal.graph.CausalReadModelRefresher.Observation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.*;

public final class CausalRefreshSchedule implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(CausalRefreshSchedule.class);
    private static final Duration POLL = Duration.ofSeconds(1);
    private static final Duration FULL_CHECK = Duration.ofHours(1);
    private final CausalReadModelRefresher projection;
    private final ScheduledThreadPoolExecutor executor;
    private final ScheduledExecutorService recoveryExecutor;
    private volatile int failures;
    private volatile boolean pending;
    private volatile Instant retryAt = Instant.MIN;
    private Instant nextFullCheck = Instant.now().plus(FULL_CHECK);
    private ScheduledFuture<?> timer;
    private Instant scheduledFor;
    private boolean started;
    private long generation;
    private Instant lastCheck;
    private final RefreshWindow window;

    public record Timing(Duration idle, Duration maxWait) {
        public Timing {
            if (idle.isNegative() || idle.isZero() || maxWait.compareTo(idle) < 0
                    || maxWait.compareTo(Duration.ofSeconds(60)) > 0) {
                throw new IllegalArgumentException("Causal refresh durations must satisfy 0 < idle <= max wait <= 60s");
            }
        }
    }

    CausalRefreshSchedule(CausalReadModelRefresher projection, Timing timing) {
        this.projection = projection;
        this.window = new RefreshWindow(timing);
        ThreadFactory threads = task -> {
            Thread thread = new Thread(task, "causal-read-model");
            thread.setDaemon(true);
            return thread;
        };
        this.executor = new ScheduledThreadPoolExecutor(1, threads);
        this.recoveryExecutor = Executors.newSingleThreadScheduledExecutor(threads);
        executor.setRemoveOnCancelPolicy(true);
    }

    synchronized void start(Runnable recovery) {
        if (started || executor.isShutdown()) return;
        started = true;
        recoveryExecutor.scheduleWithFixedDelay(() -> {
            try {
                recovery.run();
            } catch (RuntimeException failure) {
                LOG.warn("Causal publication recovery will retry", failure);
            }
        }, 10, 10, TimeUnit.SECONDS);
        wake();
    }

    void wake() { arm(Instant.now()); }

    int failures() { return failures; }
    boolean pending() { return pending; }

    private synchronized void arm(Instant desired) {
        if (!started || executor.isShutdown()) return;
        Instant due = desired.isBefore(retryAt) ? retryAt : desired;
        if (timer != null && !due.isBefore(scheduledFor)) return;
        if (timer != null) timer.cancel(false);
        scheduledFor = due;
        long next = ++generation;
        timer = executor.schedule(() -> tick(next), Math.max(0, Duration.between(Instant.now(), due).toNanos()),
                TimeUnit.NANOSECONDS);
    }

    private void tick(long next) {
        synchronized (this) {
            if (next != generation) return;
            timer = null;
        }
        Instant now = Instant.now();
        if (now.isBefore(retryAt)) {
            arm(retryAt);
            return;
        }
        try {
            Instant nextCheck = observe(now);
            lastCheck = now;
            failures = 0;
            retryAt = Instant.MIN;
            arm(nextCheck);
        } catch (RuntimeException failure) {
            pending = true;
            failures++;
            retryAt = Instant.now().plusSeconds(Math.min(60, 1L << Math.min(failures - 1, 6)));
            LOG.warn("Causal projection refresh will retry at {}", retryAt, failure);
            arm(retryAt);
        }
    }

    private Instant observe(Instant now) {
        Observation state = projection.inspect();
        pending = state.pending();
        if (state.revision() == null) throw new IllegalStateException("Causal fact database unavailable", state.error());
        if (!now.isBefore(nextFullCheck)) {
            projection.refreshNow();
            nextFullCheck = Instant.now().plus(FULL_CHECK);
            return Instant.now();
        }
        if (!pending) {
            window.clear();
            return now.plus(POLL);
        }
        Instant firstPossibleChange = lastCheck == null ? now : lastCheck;
        Instant due = window.observe(now, firstPossibleChange, state.revision(), state.state().targetTopicVersion());
        if (now.isBefore(due)) return due.isBefore(now.plus(POLL)) ? due : now.plus(POLL);
        projection.refreshIfChanged();
        window.clear();
        return Instant.now();
    }

    @Override
    public synchronized void close() {
        executor.shutdownNow();
        recoveryExecutor.shutdownNow();
    }

    static final class RefreshWindow {
        private final Timing timing;
        private Instant first;
        private Instant latest;
        private Long revision;
        private long topics;

        RefreshWindow(Timing timing) { this.timing = timing; }

        Instant observe(Instant now, Instant firstPossibleChange, long revision, long topics) {
            if (first == null) first = firstPossibleChange;
            if (!Objects.equals(this.revision, revision) || this.topics != topics) latest = now;
            this.revision = revision;
            this.topics = topics;
            Instant max = first.plus(timing.maxWait());
            Instant idle = latest.plus(timing.idle());
            return max.isBefore(idle) ? max : idle;
        }

        void clear() {
            first = null;
            revision = null;
        }
    }
}
