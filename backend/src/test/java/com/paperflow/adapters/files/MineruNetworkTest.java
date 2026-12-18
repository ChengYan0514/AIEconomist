package com.paperflow.adapters.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MineruNetworkTest {
    private static final Duration SHORT = Duration.ofMillis(250);
    private static final Duration LONG = Duration.ofSeconds(4);
    private final ObjectMapper json = new ObjectMapper();
    @TempDir Path directory;

    @Test
    void connectionTimeoutAppliesDuringStalledTlsHandshake() throws Exception {
        try (var server = new ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"));
             var http = client(SHORT, LONG, LONG)) {
            URI stalled = URI.create("https://127.0.0.1:" + server.getLocalPort() + "/");
            assertThatThrownBy(() -> http.status(stalled, "task", deadline(LONG)))
                    .isInstanceOf(HttpConnectTimeoutException.class);
        }
    }

    @Test
    void statusBodyTimeoutIsIndependentOfTransferBudget() throws Exception {
        try (var stalled = new StalledResponse();
             var http = client(LONG, SHORT, LONG)) {
            assertThatThrownBy(() -> http.status(stalled.base(), "task", deadline(LONG)))
                    .isInstanceOf(HttpTimeoutException.class);
            stalled.assertRequestArrived();
        }
    }

    @Test
    void transferTimeoutCoversUploadAndDownload() throws Exception {
        try (var stalled = new StalledResponse(); var http = client(LONG, LONG, SHORT)) {
            var upload = json.createObjectNode().put("url", "/upload");
            Path pdf = Files.writeString(directory.resolve("paper.pdf"), "%PDF-1.4");
            assertThatThrownBy(() -> http.upload(stalled.base(), pdf, upload, deadline(LONG)))
                    .isInstanceOf(HttpTimeoutException.class);
            assertThatThrownBy(() -> http.download(stalled.base(), "/download", null, deadline(LONG)))
                    .isInstanceOf(HttpTimeoutException.class);
        }
    }

    @Test
    void totalDeadlineCapsNetworkTimeoutsAndPreventsLateRequests() throws Exception {
        try (var stalled = new StalledResponse(); var http = client(LONG, LONG, LONG)) {
            assertThatThrownBy(() -> http.status(stalled.base(), "task", deadline(SHORT)))
                    .isInstanceOf(HttpTimeoutException.class);
            stalled.assertRequestArrived();
            assertThatThrownBy(() -> http.status(stalled.base(), "task", deadline(Duration.ZERO)))
                    .isInstanceOf(HttpTimeoutException.class);
        }
    }

    private MineruHttp client(Duration connect, Duration poll, Duration transfer) {
        return new MineruHttp(json, new MineruBundle(new FileStorage(directory)), connect, poll, transfer);
    }

    private static long deadline(Duration timeout) {
        return System.nanoTime() + timeout.toNanos();
    }

    private static final class StalledResponse implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newCachedThreadPool();
        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        StalledResponse() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (exchange.getRequestURI().getPath().startsWith("/v1/tasks")) {
                        exchange.sendResponseHeaders(200, 0);
                        exchange.getResponseBody().write('{');
                        exchange.getResponseBody().flush();
                    }
                    arrived.countDown();
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
        }

        URI base() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }

        void assertRequestArrived() throws InterruptedException {
            org.assertj.core.api.Assertions.assertThat(arrived.await(1, TimeUnit.SECONDS)).isTrue();
        }

        @Override public void close() {
            release.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
