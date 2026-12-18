package com.paperflow.job;

import java.util.List;
import java.util.Map;

public final class JobWorker {
    private final Map<JobKind, JobHandler> handlers;

    public JobWorker(Map<JobKind, JobHandler> handlers) {
        this.handlers = Map.copyOf(handlers);
    }

    void process(JobKind kind, List<ClaimedJob> batch) {
        var handler = handlers.get(kind);
        if (handler == null) throw new IllegalStateException("No job handler for " + kind);
        handler.run(batch);
    }
}
