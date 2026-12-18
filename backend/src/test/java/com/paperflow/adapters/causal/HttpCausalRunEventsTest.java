package com.paperflow.adapters.causal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class HttpCausalRunEventsTest {
    private HttpServer server;
    private URI base;
    private final AtomicInteger stateReads = new AtomicInteger();
    private final List<String> cursors = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void reconnectsWithCursorAndVerifiesTerminalViaState() throws Exception {
        states("SUCCEEDED");
        events(exchange -> {
            if (cursors.size() == 1) stream(exchange, 7, "RUNNING", "STAGE1");
            else stream(exchange, 8, "SUCCEEDED", "DONE");
        });
        var stages = new ArrayList<String>();
        var terminal = extractor(true).await("run", deadline(), () -> false, state -> stages.add(state.stage()));
        assertThat(cursors).containsExactly("", "7");
        assertThat(stages).containsExactly("STAGE1", "DONE");
        assertThat(terminal.resultJson()).isEqualTo("{\"claimCount\":0}");
        assertThat(stateReads.get()).isOne();
    }

    @Test
    void queriesCurrentStateAndResetsCursorAfterReplayGap() throws Exception {
        states("RUNNING", "SUCCEEDED");
        events(exchange -> {
            switch (cursors.size()) {
                case 1 -> stream(exchange, 1, "RUNNING", "STAGE1");
                case 2 -> exchange.sendResponseHeaders(409, -1);
                default -> stream(exchange, 9, "SUCCEEDED", "DONE");
            }
        });
        var terminal = extractor(true).await("run", deadline(), () -> false, state -> {});
        assertThat(terminal.status()).isEqualTo("SUCCEEDED");
        assertThat(cursors).containsExactly("", "1", "");
        assertThat(stateReads.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 405, 501})
    void fallsBackToLowFrequencyPollingOnOldEngines(int status) throws Exception {
        states("RUNNING", "SUCCEEDED");
        events(exchange -> exchange.sendResponseHeaders(status, -1));
        var start = Instant.now();
        var terminal = extractor(true).await("run", deadline(), () -> false, state -> {});
        assertThat(terminal.status()).isEqualTo("SUCCEEDED");
        assertThat(cursors).containsExactly("");
        assertThat(stateReads.get()).isEqualTo(2);
        assertThat(Duration.between(start, Instant.now())).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void terminalNotificationDoesNotReplaceAuthoritativeState() throws Exception {
        states("RUNNING", "SUCCEEDED");
        events(exchange -> stream(exchange, 1, "SUCCEEDED", "DONE"));
        var seen = new ArrayList<String>();
        var terminal = extractor(true).await("run", deadline(), () -> false, state -> seen.add(state.status()));
        assertThat(terminal.status()).isEqualTo("SUCCEEDED");
        assertThat(seen).containsExactly("RUNNING", "SUCCEEDED");
        assertThat(cursors).containsExactly("", "");
    }

    @Test
    void disabledSseUsesStateOnly() throws Exception {
        states("SUCCEEDED");
        events(exchange -> exchange.sendResponseHeaders(500, -1));
        var terminal = extractor(false).await("run", deadline(), () -> false, state -> {});
        assertThat(terminal.status()).isEqualTo("SUCCEEDED");
        assertThat(cursors).isEmpty();
    }

    private HttpCausalExtractor extractor(boolean sse) {
        return new HttpCausalExtractor(base, new ObjectMapper(), Duration.ofSeconds(5), sse);
    }

    private static Instant deadline() {
        return Instant.now().plusSeconds(8);
    }

    private void states(String... states) {
        server.createContext("/v1/runs/run", exchange -> {
            try (exchange) {
                int i = stateReads.getAndIncrement();
                String state = states[Math.min(i, states.length - 1)];
                respond(exchange, "application/json",
                        "{\"status\":\"" + state + "\",\"stage\":\"DONE\",\"result\":{\"claimCount\":0}}");
            }
        });
    }

    private void events(com.sun.net.httpserver.HttpHandler handler) {
        server.createContext("/v1/runs/run/events", exchange -> {
            try (exchange) {
                cursors.add(exchange.getRequestHeaders().getFirst("Last-Event-ID") == null
                        ? "" : exchange.getRequestHeaders().getFirst("Last-Event-ID"));
                handler.handle(exchange);
            }
        });
    }

    private static void stream(HttpExchange exchange, int id, String status, String stage) throws IOException {
        respond(exchange, "text/event-stream", ": heartbeat\n\nid: " + id + "\nevent: "
                + ("RUNNING".equals(status) ? "progress" : "terminal")
                + "\ndata: {\"engineRunId\":\"run\",\"stage\":\"" + stage + "\",\"status\":\"" + status + "\"}\n\n");
    }

    private static void respond(HttpExchange exchange, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
