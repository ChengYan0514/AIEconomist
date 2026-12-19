package com.paperflow.client.adapters.web;

import com.paperflow.client.citation.CitationEventHub;
import com.paperflow.client.citation.CitationTaskService;
import com.paperflow.client.citation.model.CitationProgressEvent;
import com.paperflow.client.citation.model.CitationTaskSummary;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class CitationTaskSse implements AutoCloseable {
    private static final int DEFAULT_QUEUE_CAPACITY = 128;
    private final CitationTaskService tasks;
    private final CitationEventHub events;
    private final ExecutorService sender;
    private final int queueCapacity;

    CitationTaskSse(CitationTaskService tasks, CitationEventHub events) {
        this(tasks, events, defaultExecutor(), DEFAULT_QUEUE_CAPACITY);
    }

    CitationTaskSse(CitationTaskService tasks, CitationEventHub events, ExecutorService sender, int queueCapacity) {
        this.tasks = tasks;
        this.events = events;
        this.sender = sender;
        this.queueCapacity = queueCapacity;
    }

    SseEmitter open(String username, UUID id) {
        var stream = events.ordered(id, () -> {
            var detail = tasks.detail(username, id);
            var opened = new Stream(sender, queueCapacity);
            if (detail.task().state().status().active()) {
                opened.unsubscribe = events.subscribe(id, opened::enqueueLive);
            }
            detail.events().forEach(event -> opened.enqueue(event, null, false));
            if (!detail.task().state().status().active()) opened.enqueue(null, detail.task().summary(), false);
            return opened;
        });
        stream.startDrainIfNeeded();
        return stream.emitter;
    }

    @Override
    public void close() {
        sender.shutdownNow();
    }

    private static ExecutorService defaultExecutor() {
        var pool = new ThreadPoolExecutor(2, 8, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(256),
                runnable -> {
                    var thread = new Thread(runnable, "citation-sse");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.CallerRunsPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private record Frame(CitationProgressEvent event, CitationTaskSummary summary) {}

    private static final class Stream {
        private final SseEmitter emitter = new SseEmitter(Duration.ofMinutes(30).toMillis());
        private final ExecutorService sender;
        private final int maxQueue;
        private final Deque<Frame> queue = new ArrayDeque<>();
        private long lastEventId;
        private boolean completeQueued;
        private boolean draining;
        private boolean closed;
        private volatile Runnable unsubscribe = () -> {};

        private Stream(ExecutorService sender, int maxQueue) {
            this.sender = sender;
            this.maxQueue = maxQueue;
            emitter.onCompletion(this::close);
            emitter.onTimeout(this::close);
            emitter.onError(error -> close());
        }

        private void enqueueLive(CitationProgressEvent event, CitationTaskSummary summary) {
            enqueue(event, summary, true);
        }

        private void enqueue(CitationProgressEvent event, CitationTaskSummary summary, boolean triggerDrain) {
            boolean overflow = false;
            boolean startDrain = false;
            synchronized (this) {
                if (closed || completeQueued) return;
                CitationProgressEvent nextEvent = (event != null && event.eventId() > lastEventId) ? event : null;
                if (nextEvent == null && summary == null) return;
                if (queue.size() >= maxQueue) {
                    closed = true;
                    queue.clear();
                    overflow = true;
                } else {
                    if (nextEvent != null) lastEventId = nextEvent.eventId();
                    if (summary != null) completeQueued = true;
                    queue.addLast(new Frame(nextEvent, summary));
                    if (triggerDrain && !draining) {
                        draining = true;
                        startDrain = true;
                    }
                }
            }
            if (overflow) disconnectSlowConsumer();
            else if (startDrain) submitDrain();
        }

        private void startDrainIfNeeded() {
            boolean terminal;
            synchronized (this) {
                if (closed || draining || queue.isEmpty()) return;
                draining = true;
                terminal = completeQueued;
            }
            // Before open returns, Spring buffers the replay. Finish a closed history
            // here so completion cannot race MVC's initialization of the emitter.
            if (terminal) drain();
            else submitDrain();
        }

        private void submitDrain() {
            try {
                sender.execute(this::drain);
            } catch (RuntimeException rejected) {
                close();
            }
        }

        private void drain() {
            while (true) {
                Frame frame;
                synchronized (this) {
                    if (closed || queue.isEmpty()) {
                        draining = false;
                        return;
                    }
                    frame = queue.pollFirst();
                }
                if (!deliver(frame)) return;
            }
        }

        private boolean deliver(Frame frame) {
            try {
                if (frame.event() != null) {
                    emitter.send(SseEmitter.event().id(Long.toString(frame.event().eventId())).name("progress")
                            .data(frame.event(), MediaType.APPLICATION_JSON));
                }
                if (frame.summary() != null) {
                    emitter.send(SseEmitter.event().name("complete").data(frame.summary(), MediaType.APPLICATION_JSON));
                    close();
                    emitter.complete();
                    return false;
                }
                return true;
            } catch (IOException | IllegalStateException disconnected) {
                close();
                return false;
            }
        }

        private void disconnectSlowConsumer() {
            unsubscribe.run();
            try {
                sender.execute(() -> emitter.completeWithError(new IllegalStateException("Slow SSE consumer")));
            } catch (RuntimeException ignored) {
                emitter.complete();
            }
        }

        private void close() {
            synchronized (this) {
                closed = true;
                queue.clear();
                draining = false;
            }
            unsubscribe.run();
        }
    }
}
