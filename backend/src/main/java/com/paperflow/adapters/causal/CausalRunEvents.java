package com.paperflow.adapters.causal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.extraction.CausalExtractionModels.EngineRunStatus;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class CausalRunEvents {
    @FunctionalInterface
    interface StateQuery {
        EngineRunStatus read() throws IOException, InterruptedException;
    }

    private final HttpClient client;
    private final ObjectMapper json;
    private final String runId;
    private final URI uri;
    private long cursor;

    CausalRunEvents(HttpClient client, ObjectMapper json, String runId, URI uri) {
        this.client = client;
        this.json = json;
        this.runId = runId;
        this.uri = uri;
    }

    EngineRunStatus await(Instant deadline, BooleanSupplier cancelled,
                          Consumer<EngineRunStatus> progress, StateQuery query)
            throws IOException, InterruptedException {
        int breaks = 0;
        while (active(deadline, cancelled) && breaks < 3) {
            try (var connection = new CausalSseConnection(client, uri, cursor)) {
                long previousCursor = cursor;
                var terminal = readUntilBreak(connection, deadline, cancelled, progress, query);
                if (terminal != null) return terminal;
                if (!active(deadline, cancelled)) return null;
                int status = connection.status();
                if (status == 404 || status == 405 || status == 501) return null;
                if (status == 409) {
                    var state = query.read();
                    progress.accept(state);
                    if (state.terminal()) return state;
                    cursor = 0;
                    breaks++;
                } else {
                    breaks = cursor > previousCursor ? 0 : breaks + 1;
                }
            } catch (IOException unavailable) {
                breaks++;
            }
            TimeUnit.MILLISECONDS.sleep(250);
        }
        return null;
    }

    private EngineRunStatus readUntilBreak(CausalSseConnection connection, Instant deadline,
                                          BooleanSupplier cancelled, Consumer<EngineRunStatus> progress,
                                          StateQuery query) throws IOException, InterruptedException {
        while (active(deadline, cancelled)) {
            var event = connection.next();
            if (event != null && event.id() > cursor) {
                var payload = json.readTree(event.data());
                if (!runId.equals(payload.path("engineRunId").asText())) return null;
                var state = CausalEngineRunResponse.decode(json, runId, payload);
                if (state.terminal()) {
                    var verified = query.read();
                    progress.accept(verified);
                    if (verified.terminal()) return verified;
                } else {
                    cursor = event.id();
                    progress.accept(state);
                }
            }
            if (connection.finished()) return null;
        }
        return null;
    }

    private static boolean active(Instant deadline, BooleanSupplier cancelled) {
        return Instant.now().isBefore(deadline) && !cancelled.getAsBoolean();
    }
}
