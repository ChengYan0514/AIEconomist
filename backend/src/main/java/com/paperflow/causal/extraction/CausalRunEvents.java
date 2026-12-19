package com.paperflow.causal.extraction;

import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalExtractionModels.RunEvent;
import com.paperflow.causal.extraction.CausalExtractionModels.RunMetrics;
import com.paperflow.causal.model.RunStage;
import com.paperflow.causal.model.RunStatus;

import java.time.Instant;

public interface CausalRunEvents {
    void publish(RunEvent event);

    default void emit(RunRow run, RunStatus status, RunStage stage, RunMetrics metrics, String code) {
        publish(new RunEvent(run.batchId(), run.runId(), run.paperId(), run.workId(), status.name(), stage.name(),
                metrics == null ? RunMetrics.empty() : metrics, code, Instant.now()));
    }
}
