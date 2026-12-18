package com.paperflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.job.JobAudit;
import com.paperflow.job.JobRunner;
import com.paperflow.job.JobStore;
import com.paperflow.job.JobWorker;
import com.paperflow.main.Paperflow;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.settings.SettingsUpdate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.paperflow.integration.WorkspaceFixture.PDF;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class AtomicParseHttpTest {
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired JobStore jobs;
    @Autowired JobWorker worker;
    @Autowired JobAudit audit;
    @Autowired TransactionTemplate transactions;
    @Autowired ServiceSettingsService settings;
    private WorkspaceHttp http;
    private MockHttpSession admin;

    @DynamicPropertySource static void configuration(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @BeforeEach void login() throws Exception {
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
        fixture.letMineruPollSucceed();
    }

    @Test
    void sameKeyYieldsSecondWorkerCopiesAndSkipsThenFailsClosedOnCorruption() throws Exception {
        String pdf = PDF.replace("1.4", "1.5");
        String first = upload("Concurrent cache source", pdf);
        String second = upload("Concurrent cache copy", pdf);
        int submissions = fixture.mineruSubmissions();
        var gate = new CountDownLatch(1);
        fixture.gateMineruResult(() -> pause(gate));
        try (var other = new JobRunner(jobs, worker, audit, transactions, Duration.ofMinutes(1), () -> true)) {
            String owner = submit(first);
            waitFor(() -> fixture.mineruSubmissions() == submissions + 1);
            String waiting = submit(second);
            other.start(100, () -> {});
            waitFor(() -> jdbc.queryForObject("""
                    SELECT available_at IS NOT NULL AND state = 'QUEUED' FROM v2_job_item WHERE job_id = CAST(? AS uuid)
                    """, Boolean.class, waiting));
            gate.countDown();
            awaitItem(owner, "SUCCEEDED");
            assertThat(awaitItem(waiting, "SUCCEEDED").path("result").path("cacheHit").asBoolean()).isTrue();
        } finally {
            gate.countDown();
            fixture.gateMineruResult(() -> {});
        }
        UUID source = pointer(first);
        UUID copy = pointer(second);
        assertThat(copy).isNotNull().isNotEqualTo(source);
        assertThat(Files.isSameFile(fixture.storage().resolve("parsed/" + source + "/images/result.png"),
                fixture.storage().resolve("parsed/" + copy + "/images/result.png"))).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_content_block WHERE parse_id = ?", Integer.class, copy)).isEqualTo(3);
        awaitItem(submit(second), "SKIPPED");
        assertThat(pointer(second)).isEqualTo(copy);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_audit_event WHERE action = 'PAPER_PUBLISH' AND object_id = ?",
                Integer.class, second)).isEqualTo(1);
        corruptAndVerify(source, copy, second, submissions + 1);
    }

    @Test
    void lateResultAfterReplacementAndUnversionedItemsCannotPublish() throws Exception {
        String paper = upload("Replacing an in-flight original", PDF.replace("1.4", "1.6"));
        int submissions = fixture.mineruSubmissions();
        var gate = new CountDownLatch(1);
        fixture.gateMineruResult(() -> pause(gate));
        try {
            String job = submit(paper);
            waitFor(() -> fixture.mineruSubmissions() == submissions + 1);
            var request = multipart(org.springframework.http.HttpMethod.PUT, "/api/papers/{id}/file", paper)
                    .file(pdf(PDF.replace("1.4", "1.7"))).param("version", "1");
            mvc.perform(http.write(request, admin, null)).andExpect(status().isOk());
            gate.countDown();
            awaitItem(job, "FAILED");
            assertThat(pointer(paper)).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_parse_artifact WHERE paper_id = ?", Long.class, paper)).isZero();
            assertThat(jdbc.queryForObject("SELECT original_sha256 FROM v2_paper WHERE paper_id = ?", String.class, paper))
                    .isEqualTo(com.paperflow.fulltext.Sha256.text(PDF.replace("1.4", "1.7")));
        } finally {
            gate.countDown();
            fixture.gateMineruResult(() -> {});
        }
        UUID old = UUID.randomUUID();
        jdbc.update("INSERT INTO v2_job (job_id, kind, username) VALUES (?, 'PARSE', 'integration')", old);
        jdbc.update("""
                INSERT INTO v2_job_item (job_id, kind, sequence, target, paper_id, file_revision, state)
                VALUES (?, 'PARSE', 1, 'Old pipeline item', ?, 2, 'QUEUED')
                """, old, paper);
        awaitItem(old.toString(), "FAILED");
        assertThat(fixture.mineruSubmissions()).isEqualTo(submissions + 1);
    }

    @Test
    void invalidNewResultPreservesPriorPublishedFullText() throws Exception {
        String paper = upload("Previously published fulltext", PDF.replace("1.4", "1.8"));
        awaitItem(submit(paper), "SUCCEEDED");
        UUID published = pointer(paper);
        var tier = settings.current().mineru().tier();
        try {
            changeTier(tier.equals("basic") ? "standard" : "basic");
            fixture.malformedMineruResult(true);
            awaitItem(submit(paper), "FAILED");
            assertThat(pointer(paper)).isEqualTo(published);
            mvc.perform(get("/api/papers/{id}/blocks", paper).session(admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].text").value("Parsed body"));
        } finally {
            fixture.malformedMineruResult(false);
            changeTier(tier);
        }
    }

    private void corruptAndVerify(UUID source, UUID copy, String paper, int submissions) throws Exception {
        Files.writeString(fixture.storage().resolve("parsed/" + source + "/images/result.png"), "corruption");
        assertThat(awaitItem(submit(paper), "FAILED").path("message").asText()).contains("缓存完整性");
        assertThat(pointer(paper)).isEqualTo(copy);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_parse_cache WHERE parse_id = ?", Integer.class, source)).isEqualTo(1);
        assertThat(fixture.mineruSubmissions()).isEqualTo(submissions);
    }

    private void changeTier(String tier) {
        settings.update("integration", new SettingsUpdate(
                new SettingsUpdate.MineruUpdate(null, tier, null), null, null, null));
    }

    private UUID pointer(String paper) {
        return jdbc.queryForObject("SELECT published_parse_id FROM v2_paper WHERE paper_id = ?", UUID.class, paper);
    }

    private String upload(String title, String body) throws Exception {
        var response = mvc.perform(http.write(multipart("/api/papers").file(pdf(body)).param("title", title)
                .param("sourceId", "S123").param("year", "2024").param("authors", "Alice"), admin, null))
                .andExpect(status().isCreated()).andReturn();
        return http.body(response).path("paperId").asText();
    }

    private static MockMultipartFile pdf(String body) {
        return new MockMultipartFile("file", "paper.pdf", "application/pdf", body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String submit(String paper) throws Exception {
        var request = json.valueToTree(Map.of("kind", "PARSE", "paperIds", List.of(paper)));
        return http.body(mvc.perform(http.write(post("/api/jobs"), admin, request))
                .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    }

    private JsonNode awaitItem(String id, String state) throws Exception {
        waitFor(() -> state.equals(jobs.items(UUID.fromString(id), null, 1, 0).get(0).state()));
        return http.body(mvc.perform(get("/api/jobs/{id}/items", id).session(admin)).andExpect(status().isOk()).andReturn())
                .path("items").get(0);
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(30);
        assertThat(condition.getAsBoolean()).as("operation reached the expected state").isTrue();
    }

    private static void pause(CountDownLatch gate) {
        try {
            if (!gate.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Result gate did not open");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
