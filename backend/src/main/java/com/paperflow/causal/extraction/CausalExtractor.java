package com.paperflow.causal.extraction;

import com.paperflow.causal.extraction.CausalExtractionModels.*;
import com.paperflow.causal.model.IngestionMode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface CausalExtractor {
    EngineHealth health();
    String submit(UUID runId, String workId, IngestionMode mode, int maxCalls, String resumeEngineRunId,
                  List<BlockExportRow> blocks) throws IOException, InterruptedException;
    EngineRunStatus poll(String engineRunId) throws IOException, InterruptedException;
    default EngineRunStatus await(String engineRunId, Instant deadline, BooleanSupplier cancelled,
                                  Consumer<EngineRunStatus> progress) throws IOException, InterruptedException {
        while (Instant.now().isBefore(deadline) && !cancelled.getAsBoolean()) {
            var state = poll(engineRunId);
            progress.accept(state);
            if (state.terminal()) return state;
            for (int i = 0; i < 2 && Instant.now().isBefore(deadline) && !cancelled.getAsBoolean(); i++) {
                TimeUnit.MILLISECONDS.sleep(1000);
            }
        }
        return null;
    }
    void cancel(String engineRunId) throws IOException, InterruptedException;
    List<ArtifactInfo> artifacts(String engineRunId) throws IOException, InterruptedException;
    InputStream openArtifact(String engineRunId, String name) throws IOException, InterruptedException;
}
