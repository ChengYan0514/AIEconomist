package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.main.Paperflow;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = Paperflow.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.compression.min-response-size=1", "PAPERFLOW_DB_POOL_SIZE=4", "PAPERFLOW_JOB_DELAY=10000"})
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class HttpCompressionTest {
    private static WorkspaceFixture fixture;
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired HikariDataSource pool;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) { fixture = WorkspaceFixture.configure(properties); }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @Test
    void compressesJsonAndCsvWhilePdfAndLiveEventsStayUncompressed() throws Exception {
        assertThat(pool.getMaximumPoolSize()).isEqualTo(4);
        String session = login();
        var csv = connection("/api/papers/export", session);
        assertThat(csv.getResponseCode()).isEqualTo(200);
        assertThat(csv.getContentEncoding()).isEqualTo("gzip");
        try (var input = new GZIPInputStream(csv.getInputStream())) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).contains("legacy-001");
        }
        var pdf = connection("/api/papers/legacy-001/file", session);
        assertThat(pdf.getResponseCode()).isEqualTo(200);
        assertThat(pdf.getContentEncoding()).isNull();
        try (var input = pdf.getInputStream()) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).startsWith("%PDF");
        }
        assertImmediateEvent(session);
    }

    private void assertImmediateEvent(String session) throws Exception {
        var batch = UUID.randomUUID();
        jdbc.update("INSERT INTO v2_causal_batch (batch_id, ingestion_mode) VALUES (?, 'RAW')", batch);
        var events = connection("/api/causal/extractions/" + batch + "/events", session);
        try {
            assertThat(events.getResponseCode()).isEqualTo(200);
            assertThat(events.getContentEncoding()).isNull();
            assertThat(events.getContentType()).startsWith("text/event-stream");
            try (var input = new BufferedReader(new InputStreamReader(events.getInputStream(), StandardCharsets.UTF_8))) {
                assertThat(input.readLine()).isEqualTo("event:connected");
                assertThat(input.readLine()).contains(batch.toString());
            }
        } finally {
            events.disconnect();
        }
    }

    private String login() throws Exception {
        var csrf = connection("/api/csrf", null);
        assertThat(csrf.getResponseCode()).isEqualTo(200);
        assertThat(csrf.getContentEncoding()).isEqualTo("gzip");
        var login = connection("/api/session", sessionCookie(csrf));
        try (var input = new GZIPInputStream(csrf.getInputStream())) {
            var token = json.readTree(input);
            login.setRequestProperty(token.path("headerName").asText(), token.path("token").asText());
        }
        login.setRequestMethod("POST");
        login.setRequestProperty("Content-Type", "application/json");
        login.setDoOutput(true);
        try (var output = login.getOutputStream()) {
            output.write("""
                    {"username":"integration","password":"workspace-test-password"}
                    """.getBytes(StandardCharsets.UTF_8));
        }
        assertThat(login.getResponseCode()).isEqualTo(200);
        String cookie = sessionCookie(login);
        try (var input = login.getInputStream()) {
            input.readAllBytes();
        }
        return cookie;
    }

    private HttpURLConnection connection(String path, String session) throws Exception {
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(3000);
        connection.setRequestProperty("Accept-Encoding", "gzip");
        if (session != null) connection.setRequestProperty("Cookie", session);
        return connection;
    }

    private String sessionCookie(HttpURLConnection connection) {
        return connection.getHeaderFields().entrySet().stream()
                .filter(header -> "Set-Cookie".equalsIgnoreCase(header.getKey()))
                .flatMap(header -> header.getValue().stream())
                .filter(value -> value.startsWith("PAPERFLOW_SESSION="))
                .map(value -> value.split(";", 2)[0]).findFirst().orElseThrow();
    }
}
