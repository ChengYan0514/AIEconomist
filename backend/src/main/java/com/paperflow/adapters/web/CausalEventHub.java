package com.paperflow.adapters.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.paperflow.causal.extraction.CausalBatchStore;
import com.paperflow.causal.extraction.CausalExtractionModels.RunEvent;
import com.paperflow.causal.extraction.CausalRunEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public final class CausalEventHub implements CausalRunEvents {
    private static final Logger LOG = LoggerFactory.getLogger(CausalEventHub.class);
    private static final long TIMEOUT_MILLIS = 30 * 60 * 1000L;
    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final CausalBatchStore store;

    record Message(@JsonUnwrapped RunEvent event, String batchStatus) {}

    public CausalEventHub(CausalBatchStore store) {
        this.store = store;
    }

    SseEmitter subscribe(UUID batchId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        Runnable cleanup = () -> remove(batchId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        try {
            emitter.send(SseEmitter.event().name("connected").data(Map.of("batchId", batchId.toString())));
            subscribers.compute(batchId, (id, list) -> {
                if (list == null) list = new CopyOnWriteArrayList<>();
                list.add(emitter);
                return list;
            });
        } catch (IOException | IllegalStateException error) {
            cleanup.run();
        }
        return emitter;
    }

    @Override
    public void publish(RunEvent event) {
        var list = subscribers.get(event.batchId());
        if (list == null || list.isEmpty()) return;
        Message message;
        try {
            var view = store.findBatchView(event.batchId());
            message = new Message(event, view == null ? "RUNNING" : view.status());
        } catch (RuntimeException error) {
            LOG.warn("Cannot load batch status for SSE event {}", event.runId(), error);
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name("run").data(message));
            } catch (IOException | RuntimeException error) {
                remove(event.batchId(), emitter);
                LOG.debug("Closed SSE subscription for batch {}", event.batchId(), error);
            }
        }
    }

    private void remove(UUID batchId, SseEmitter emitter) {
        subscribers.computeIfPresent(batchId, (id, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }
}
