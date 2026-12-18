package com.paperflow.causal.extraction;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.extraction.CausalBatchStore.BatchRow;
import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalExtractionModels.*;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public final class CausalBatchRunner implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(CausalBatchRunner.class);
    private static final Set<String> BARE_CODES = Set.of("CANCELLED", "INPUT_CHANGED");

    private final CausalBatchStore store;
    private final CausalExtractor extractor;
    private final CausalPublicationExecutor publisher;
    private final AuditLog audit;
    private final ExecutorService executor;
    private final Duration timeout;
    private final java.util.function.IntSupplier maxCalls;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public CausalBatchRunner(
            CausalBatchStore store, CausalExtractor extractor, CausalPublicationExecutor publisher, AuditLog audit,
            int maxConcurrency, Duration timeout, java.util.function.IntSupplier maxCalls
    ) {
        this.store = store;
        this.extractor = extractor;
        this.publisher = publisher;
        this.audit = audit;
        this.timeout = timeout;
        this.maxCalls = maxCalls;
        this.executor = Executors.newFixedThreadPool(maxConcurrency, task -> {
            Thread thread = new Thread(task, "causal-extraction-runner");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void dispatch(UUID batchId, String actor) {
        BatchRow batch = store.findBatch(batchId);
        if (batch == null || batch.cancelled()) return;
        for (RunRow run : store.listQueuedRuns(batchId)) {
            if (inFlight.add(run.runId())) executor.submit(() -> executeRun(batch, run, actor));
        }
    }

    public void cancel(UUID batchId) {
        for (RunRow run : store.listCancelledEngineRuns(batchId)) {
            if (run.engineRunId() != null && !run.engineRunId().isBlank()) {
                try { extractor.cancel(run.engineRunId()); }
                catch (Exception ignored) { log.debug("Ignoring engine cancel error for {}", run.engineRunId()); }
            }
        }
        store.finalizeBatchIfComplete(batchId);
    }

    public void reconcileOnStartup() {
        publisher.reconcilePublications(true);
        for (RunRow run : store.listInterruptedRuns()) {
            BatchRow batch = store.findBatch(run.batchId());
            if (batch != null && !batch.cancelled() && run.engineRunId() != null) {
                if (inFlight.add(run.runId())) executor.submit(() -> executeRun(batch, run, "system"));
            } else {
                store.markFailed(run.runId(), "INTERRUPTED", "服务重启导致运行中断，可重试继续", run.metricsJson());
                store.finalizeBatchIfComplete(run.batchId());
            }
        }
    }

    public void reconcilePublications() {
        publisher.reconcilePublications(false);
    }

    public CausalPublicationExecutor publisher() {
        return publisher;
    }

    private void executeRun(BatchRow batch, RunRow run, String actor) {
        try {
            if (isCancelled(batch.batchId())) return;
            var input = publisher.verifyBlocks(run);
            String inputHash = publisher.hashForRun(run, input);
            EngineRunStatus terminal = obtainEngineResult(batch, run, input.blocks(), inputHash);
            if (isCancelled(batch.batchId())) return;
            if (batch.reviewPolicy() == com.paperflow.causal.model.ReviewPolicy.MANUAL_REVIEW) {
                publisher.holdForReview(batch.batchId(), run, terminal, actor);
            } else {
                publisher.publish(batch.batchId(), run, inputHash, terminal, actor);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            handleFailure(batch.batchId(), run, actor, "CANCELLED", "运行已中断");
        } catch (Exception error) {
            String code = extractCode(error.getMessage());
            String message = code != null ? error.getMessage() : "因果抽取执行失败，请检查引擎日志或重试";
            if (code == null) log.warn("Causal extraction run {} failed", run.runId(), error);
            handleFailure(batch.batchId(), run, actor, code == null ? "EXTRACTION_FAILED" : code, message);
        } finally {
            inFlight.remove(run.runId());
            store.finalizeBatchIfComplete(batch.batchId());
        }
    }

    private EngineRunStatus obtainEngineResult(
            BatchRow batch, RunRow run, List<BlockExportRow> blocks, String inputHash
    ) throws IOException, InterruptedException {
        if (run.status() == RunStatus.RUNNING) return awaitEngine(batch.batchId(), run, run.engineRunId());
        if (run.engineRunId() != null && !run.engineRunId().isBlank()) {
            EngineRunStatus existing = safePoll(run.engineRunId());
            if (existing != null && (!existing.terminal() || "SUCCEEDED".equals(existing.status()))) {
                store.markRunning(run.runId(), inputHash, run.engineRunId(), RunStage.PREPARE);
                return existing.terminal() ? existing : awaitEngine(batch.batchId(), run, run.engineRunId());
            }
        }
        String engineId = extractor.submit(run.runId(), run.workId(), batch.mode(), maxCalls.getAsInt(), run.engineRunId(), blocks);
        if (isCancelled(batch.batchId())) {
            extractor.cancel(engineId);
            throw new IllegalStateException("CANCELLED");
        }
        store.markRunning(run.runId(), inputHash, engineId, RunStage.PREPARE);
        publisher.emit(batch.batchId(), run, RunStatus.RUNNING, RunStage.PREPARE, RunMetrics.empty(), null);
        return awaitEngine(batch.batchId(), run, engineId);
    }

    private EngineRunStatus awaitEngine(UUID batchId, RunRow run, String engineId) throws IOException, InterruptedException {
        var stage = new java.util.concurrent.atomic.AtomicReference<>(run.stage());
        var terminal = extractor.await(engineId, Instant.now().plus(timeout), () -> isCancelled(batchId), status -> {
            RunStage current = RunStage.fromEngine(status.stage());
            if (current != stage.getAndSet(current) && !status.terminal()) {
                store.updateProgress(run.runId(), current, publisher.writeJson(status.usage()));
                publisher.emit(batchId, run, RunStatus.RUNNING, current, status.usage(), null);
            }
        });
        if (terminal == null) {
            extractor.cancel(engineId);
            if (isCancelled(batchId)) throw new IllegalStateException("CANCELLED");
            throw new IllegalStateException("EXECUTION_TIMEOUT: 因果抽取超时，可重试复用已完成阶段");
        }
        return switch (terminal.status()) {
            case "SUCCEEDED" -> terminal;
            case "CANCELLED" -> throw new IllegalStateException("CANCELLED");
            default -> throw new IllegalStateException(
                    Objects.requireNonNullElse(terminal.errorCode(), "ENGINE_FAILED") + ": "
                            + Objects.requireNonNullElse(terminal.errorMessage(), "引擎执行失败"));
        };
    }

    private void handleFailure(UUID batchId, RunRow run, String actor, String code, String message) {
        if ("CANCELLED".equals(code) || isCancelled(batchId)) {
            store.markCancelled(run.runId());
            publisher.emit(batchId, run, RunStatus.CANCELLED, run.stage(), RunMetrics.empty(), "CANCELLED");
            return;
        }
        var latest = store.findRun(run.runId());
        if (latest == null || latest.status() == RunStatus.PUBLISHING || latest.status() == RunStatus.SUCCEEDED) return;
        store.markFailed(run.runId(), code, message, run.metricsJson());
        audit.record(actor, "CAUSAL_RUN_FAILED", "CAUSAL_RUN", run.runId().toString(), AuditOutcome.FAILED,
                Map.of("batchId", batchId.toString(), "workId", Objects.toString(run.workId(), ""), "code", code));
        publisher.emit(batchId, run, RunStatus.FAILED, run.stage(), RunMetrics.empty(), code);
    }

    private EngineRunStatus safePoll(String engineRunId) {
        try { return extractor.poll(engineRunId); } catch (Exception ignored) { return null; }
    }

    private boolean isCancelled(UUID batchId) {
        BatchRow latest = store.findBatch(batchId);
        return latest == null || latest.cancelled();
    }

    private static String extractCode(String message) {
        if (message == null) return null;
        int colon = message.indexOf(':');
        if (colon > 0 && colon <= 64) {
            String prefix = message.substring(0, colon).strip();
            if (prefix.matches("[A-Z0-9_]{3,64}")) return prefix;
        }
        return BARE_CODES.contains(message) ? message : null;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
