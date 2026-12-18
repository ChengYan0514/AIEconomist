package com.paperflow.adapters.causal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

final class CausalSseConnection implements Flow.Subscriber<String>, AutoCloseable {
    record Event(long id, String data) {}

    private final ArrayBlockingQueue<Event> events = new ArrayBlockingQueue<>(32);
    private final CompletableFuture<HttpResponse<Void>> response;
    private volatile Flow.Subscription subscription;
    private volatile boolean closed;
    private volatile long activity = System.nanoTime();
    private volatile int status;
    private long id;
    private String data;

    CausalSseConnection(HttpClient client, URI uri, long cursor) {
        var request = HttpRequest.newBuilder(uri).header("Accept", "text/event-stream").GET();
        if (cursor > 0) request.header("Last-Event-ID", Long.toString(cursor));
        response = client.sendAsync(request.build(), info -> {
            status = info.statusCode();
            String contentType = info.headers().firstValue("Content-Type").orElse("");
            if (status == 200 && contentType.startsWith("text/event-stream")) {
                return HttpResponse.BodySubscribers.fromLineSubscriber(this);
            }
            if (status == 200) status = 501;
            return HttpResponse.BodySubscribers.discarding();
        });
    }

    Event next() throws InterruptedException {
        return events.poll(1, TimeUnit.SECONDS);
    }

    boolean finished() {
        return (response.isDone() && events.isEmpty())
                || System.nanoTime() - activity >= TimeUnit.SECONDS.toNanos(25);
    }

    int status() {
        return status;
    }

    @Override
    public synchronized void onSubscribe(Flow.Subscription value) {
        subscription = value;
        if (closed) value.cancel();
        else value.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(String line) {
        activity = System.nanoTime();
        if (line.isEmpty()) {
            if (id > 0 && data != null) {
                var event = new Event(id, data);
                if (!events.offer(event)) {
                    events.poll();
                    events.offer(event);
                }
            }
            id = 0;
            data = null;
        } else if (line.startsWith("id:")) {
            try {
                id = Long.parseLong(line.substring(3).strip());
            } catch (NumberFormatException invalid) {
                id = 0;
            }
        } else if (line.startsWith("data:")) {
            data = line.substring(5).stripLeading();
        }
    }

    @Override public void onError(Throwable error) {}
    @Override public void onComplete() {}

    @Override
    public synchronized void close() {
        closed = true;
        if (subscription != null) subscription.cancel();
        response.cancel(true);
    }
}
