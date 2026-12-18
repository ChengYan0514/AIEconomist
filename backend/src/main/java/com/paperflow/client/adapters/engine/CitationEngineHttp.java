package com.paperflow.client.adapters.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.client.citation.CitationEngine.CancellationSignal;
import com.paperflow.client.citation.CitationEngine.EngineFailure;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

final class CitationEngineHttp implements AutoCloseable {
    enum Op {
        SUBMIT(Duration.ofSeconds(15)),
        POLL(Duration.ofSeconds(15)),
        DOWNLOAD(Duration.ofSeconds(30));

        final Duration limit;
        Op(Duration limit) { this.limit = limit; }
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(2);
    private static final long HEALTH_CACHE_NANOS = Duration.ofSeconds(3).toNanos();

    private final ExecutorService ioPool = CitationEnginePools.ioExecutor();
    private final ScheduledExecutorService scheduler = CitationEnginePools.pollScheduler();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).executor(ioPool).build();
    private final String baseUrl;
    private final Duration timeout;
    private final Duration interval;
    private final ObjectMapper json;
    private volatile HealthCache healthCache;

    CitationEngineHttp(URI url, Duration timeout, Duration interval, ObjectMapper json) {
        this.baseUrl = url.toString().replaceFirst("/+$", "");
        this.timeout = timeout;
        this.interval = interval;
        this.json = json;
    }

    boolean healthy(String path) {
        var cached = healthCache;
        if (cached != null && cached.path().equals(path) && System.nanoTime() < cached.expiresAt()) return cached.ok();
        boolean ok = probeHealth(path);
        healthCache = new HealthCache(path, ok, System.nanoTime() + HEALTH_CACHE_NANOS);
        return ok;
    }

    private boolean probeHealth(String path) {
        try {
            return exchange("GET", path, null, HEALTH_TIMEOUT, false, 200).path("status").asText().equals("ok");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (EngineFailure failure) {
            return false;
        }
    }

    void invalidateHealth() { healthCache = null; }
    Run run(CancellationSignal cancelled) { return new Run(System.nanoTime() + timeout.toNanos(), cancelled); }

    String runPath(String root, JsonNode reply, String field) {
        var id = reply.path(field).asText("");
        if (id.isBlank() || id.length() > 128 || id.equals(".") || id.equals("..")) {
            throw new EngineFailure("CITATION_ENGINE_FAILED", "引擎未返回有效的运行标识");
        }
        return root + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20");
    }

    String withQuery(String path, String name, String value) {
        if (value == null || value.isBlank()) return path;
        return path + (path.contains("?") ? "&" : "?") + name + "="
                + URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    void cancel(String path) {
        boolean interrupted = Thread.interrupted();
        try { exchange("DELETE", path, null, HEALTH_TIMEOUT, false, 200, 204); }
        catch (InterruptedException error) { interrupted = true; }
        catch (EngineFailure ignored) {}
        finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        ioPool.shutdownNow();
    }

    private JsonNode exchange(String method, String path, Object body, Duration limit, boolean trackHealth, int... accepted)
            throws InterruptedException {
        try {
            var request = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(limit)
                    .header("Accept", "application/json");
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            if (body != null) request.header("Content-Type", "application/json");
            var response = send(request.build(), limit);
            for (int status : accepted) {
                if (status == response.statusCode()) {
                    return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
                }
            }
            if (trackHealth) invalidateHealth();
            throw new EngineFailure("CITATION_ENGINE_FAILED", "引擎请求失败（HTTP " + response.statusCode() + "）");
        } catch (IOException | IllegalArgumentException error) {
            if (trackHealth) invalidateHealth();
            throw new EngineFailure("CITATION_ENGINE_FAILED", "无法读取引擎响应");
        } catch (EngineFailure failure) {
            if (trackHealth) invalidateHealth();
            throw failure;
        }
    }

    private HttpResponse<String> send(HttpRequest request, Duration limit) throws InterruptedException {
        var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return response.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            response.cancel(true);
            throw timedOut();
        } catch (InterruptedException error) {
            response.cancel(true);
            throw error;
        } catch (ExecutionException error) {
            if (error.getCause() instanceof HttpTimeoutException) throw timedOut();
            throw new EngineFailure("CITATION_ENGINE_FAILED", "无法读取引擎响应");
        }
    }

    private EngineFailure timedOut() { return new EngineFailure("CITATION_ENGINE_TIMEOUT", "引擎运行超时"); }
    private record HealthCache(String path, boolean ok, long expiresAt) {}

    final class Run {
        private final long deadline;
        private final CancellationSignal cancelled;

        private Run(long deadline, CancellationSignal cancelled) {
            this.deadline = deadline;
            this.cancelled = cancelled;
        }

        JsonNode exchange(Op op, String method, String path, Object body, int status) throws InterruptedException {
            cancelled.check();
            long limit = Math.min(op.limit.toNanos(), remaining());
            var reply = CitationEngineHttp.this.exchange(method, path, body, Duration.ofNanos(limit), true, status);
            cancelled.check();
            return reply;
        }

        void awaitNextPoll() throws InterruptedException {
            cancelled.check();
            long delay = Math.min(interval.toNanos(), remaining());
            var signal = new CompletableFuture<Void>();
            var scheduled = scheduler.schedule(() -> signal.complete(null), delay, TimeUnit.NANOSECONDS);
            try {
                while (!signal.isDone()) {
                    cancelled.check();
                    try { signal.get(100, TimeUnit.MILLISECONDS); }
                    catch (TimeoutException ignored) {}
                }
                cancelled.check();
            } catch (InterruptedException error) {
                scheduled.cancel(false);
                throw error;
            } catch (ExecutionException ignored) {
                cancelled.check();
            }
        }

        private long remaining() {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw timedOut();
            return remaining;
        }
    }
}
