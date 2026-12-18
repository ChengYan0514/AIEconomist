package com.paperflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.main.Paperflow;
import com.paperflow.fulltext.ParseArtifact.CacheKey;
import com.paperflow.fulltext.ParseCache;
import com.paperflow.fulltext.PdfParser;
import com.paperflow.fulltext.Sha256;
import java.nio.file.Files;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = Paperflow.class, properties = {"paperflow.mineru-batch-size=8", "paperflow.mineru-in-flight=16"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class BatchParseHttpTest {
    private static WorkspaceFixture fixture;
    private static BatchMineru mineru;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ParseCache cache;
    @Autowired PdfParser parser;
    private WorkspaceHttp http;
    private MockHttpSession admin;

    @DynamicPropertySource static void configuration(DynamicPropertyRegistry properties) throws Exception {
        fixture = WorkspaceFixture.configure(properties);
        mineru = new BatchMineru();
        properties.add("paperflow.mineru-url", mineru::url);
    }

    @AfterAll static void stop() {
        if (fixture != null) fixture.close();
        if (mineru != null) mineru.close();
    }

    @BeforeEach void login() throws Exception {
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
        mineru.sizes.clear();
        mineru.polls.set(0);
        mineru.polledTasks.clear();
    }

    @Test
    void reverseReceiptsAndPartialFailuresPublishOnlyEachSuccessfulPaper() throws Exception {
        String source = upload("source", "cached");
        await(submit(List.of(source)));
        var papers = new ArrayList<String>();
        for (String marker : List.of("cached", "one", "two", "failed", "cancelled", "expired", "upload-error",
                "download-error", "commit-error", "validation-error", "leased")) {
            papers.add(upload("batch-" + marker, marker));
        }
        String originalPath = jdbc.queryForObject("SELECT original_path FROM v2_paper WHERE paper_id = ?",
                String.class, papers.get(9));
        Files.writeString(fixture.storage().resolve(originalPath), "invalid PDF");
        rejectCommitForOnePaper();
        var key = new CacheKey(Sha256.text("%PDF-1.4\nleased"), parser.profile().parserFingerprint());
        String job;
        try (var lease = cache.tryAcquire(key)) {
            assertThat(lease).isNotNull();
            job = submit(papers);
            var results = await(job, 10);
            assertThat(results).extracting(item -> item.path("state").asText()).containsExactly(
                    "SUCCEEDED", "SUCCEEDED", "SUCCEEDED", "FAILED", "FAILED", "FAILED", "FAILED", "FAILED",
                    "FAILED", "FAILED", "QUEUED");
            assertThat(results.get(0).path("result").path("cacheHit").asBoolean()).isTrue();
            assertThat(mineru.sizes).containsExactly(1, 8);
            assertThat(mineru.polls.get()).isLessThan(8);
            assertThat(publishedText(papers.get(1))).isEqualTo("one");
            assertThat(publishedText(papers.get(2))).isEqualTo("two");
            for (String paper : papers.subList(3, papers.size())) assertThat(publishedText(paper)).isNull();
        }
        assertThat(await(job).get(10).path("state").asText()).isEqualTo("SUCCEEDED");
        assertThat(publishedText(papers.get(10))).isEqualTo("leased");
        assertThat(mineru.sizes).containsExactly(1, 8, 1);
    }

    @Test
    void retriesCoalesceMatchingCheckpointsAndIgnoreAnIdFromAnotherInstance() throws Exception {
        var papers = List.of(upload("Recovery first", "resume-one"), upload("Recovery second", "resume-two"),
                upload("Recovery third", "resume-three"));
        mineru.rejectPolls = true;
        String failed = submit(papers);
        try {
            assertThat(await(failed)).extracting(item -> item.path("state").asText()).containsOnly("FAILED");
        } finally {
            mineru.rejectPolls = false;
        }
        String shared = jdbc.queryForObject("""
                SELECT DISTINCT result->>'taskId' FROM v2_job_item WHERE job_id = CAST(? AS uuid)
                """, String.class, failed);
        assertThat(shared).isNotBlank();
        jdbc.update("""
                UPDATE v2_job_item SET result = result || '{"taskId":"foreign-task","serviceIdentity":"old-instance"}'
                WHERE job_id = CAST(? AS uuid) AND sequence = 3
                """, failed);
        mineru.polledTasks.clear();
        String retry = http.body(mvc.perform(http.write(post("/api/jobs/{id}/retry", failed), admin, null))
                .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
        assertThat(await(retry)).extracting(item -> item.path("state").asText()).containsOnly("SUCCEEDED");
        assertThat(mineru.sizes).containsExactly(3, 1);
        assertThat(mineru.polledTasks).doesNotContain("foreign-task");
        assertThat(mineru.polledTasks.stream().filter(shared::equals).count()).isEqualTo(1);
    }

    private void rejectCommitForOnePaper() {
        jdbc.execute("""
                CREATE FUNCTION fail_parse_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'injected failure at parse commit';
                END
                $$
                """);
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER fail_parse_commit
                AFTER INSERT ON v2_content_block DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW WHEN (NEW.body = 'commit-error') EXECUTE FUNCTION fail_parse_commit()
                """);
    }

    private String publishedText(String paper) {
        return jdbc.queryForObject("""
                SELECT b.body FROM v2_paper p LEFT JOIN v2_content_block b ON b.parse_id = p.published_parse_id
                WHERE p.paper_id = ?
                """, String.class, paper);
    }

    private String upload(String title, String marker) throws Exception {
        var pdf = new MockMultipartFile("file", "same.pdf", "application/pdf",
                ("%PDF-1.4\n" + marker).getBytes(StandardCharsets.UTF_8));
        return http.body(mvc.perform(http.write(multipart("/api/papers").file(pdf).param("title", title)
                        .param("sourceId", "S123").param("year", "2024").param("authors", "Alice"), admin, null))
                .andExpect(status().isCreated()).andReturn()).path("paperId").asText();
    }

    private String submit(List<String> papers) throws Exception {
        return http.body(mvc.perform(http.write(post("/api/jobs"), admin, json.valueToTree(Map.of("kind", "PARSE", "paperIds", papers))))
                .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    }

    private List<JsonNode> await(String job) throws Exception {
        return await(job, Integer.MAX_VALUE);
    }

    private List<JsonNode> await(String job, int prefix) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < deadline) {
            var items = new ArrayList<JsonNode>();
            http.body(mvc.perform(get("/api/jobs/{id}/items", job).session(admin)).andExpect(status().isOk()).andReturn())
                    .path("items").forEach(items::add);
            if (!items.isEmpty() && items.stream().limit(prefix).allMatch(item ->
                    List.of("FAILED", "SUCCEEDED", "SKIPPED").contains(item.path("state").asText()))) return items;
            Thread.sleep(80);
        }
        throw new AssertionError("Parse items did not finish");
    }
}
