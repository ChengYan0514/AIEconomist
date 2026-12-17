package com.paperflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.main.Paperflow;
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

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.paperflow.integration.WorkspaceFixture.PDF;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class OpenAlexBatchHttpTest {
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    private WorkspaceHttp http;
    private MockHttpSession admin;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @BeforeEach void signIn() throws Exception {
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
    }

    @Test
    void importsDistinctWorksFromAllLocationsWithinInclusiveYearBounds() throws Exception {
        String snapshot = fixture.snapshot();
        jdbc.update("INSERT INTO " + snapshot + ".works VALUES ('W700', 2029, 'Shared', null),"
                + "('W701', 2030, 'Last Year', null), ('W702', 2031, 'Out of Range', null)");
        jdbc.update("INSERT INTO " + snapshot + ".works_locations VALUES ('W700', 'S123'), ('W700', 'S124'),"
                + "('W700', 'S124'), ('W701', 'S124'), ('W702', 'S124'), ('W703', 'S124')");
        jdbc.update("INSERT INTO " + snapshot + ".works_topics VALUES ('W700', 'T1'), ('W700', 'T1')");
        jdbc.update("INSERT INTO " + snapshot + ".works SELECT 'Wextra' || n, 2030, 'Extra work', null FROM generate_series(1, 501) n");
        jdbc.update("INSERT INTO " + snapshot + ".works_locations SELECT 'Wextra' || n, 'S124' FROM generate_series(1, 501) n");
        assertThat(importWorks("S123", 2029, 2029)).isEqualTo(1);
        assertThat(importWorks("S124", 2029, 2030)).isEqualTo(503);
        assertThat(importWorks("S124", 2029, 2030)).isEqualTo(503);
        assertThat(jdbc.queryForList("SELECT source_id FROM work_source WHERE work_id = 'W700' ORDER BY source_id", String.class))
                .containsExactly("S123", "S124");
        assertThat(jdbc.queryForObject("SELECT revision FROM v2_openalex_topic_revision", Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForList("SELECT work_id FROM work WHERE work_id IN ('W702', 'W703')", String.class)).isEmpty();
    }

    @Test
    void keepsThreeFullTitleCandidatesAndGivesTheDoiMatchPriority() throws Exception {
        jdbc.update("""
                INSERT INTO work VALUES ('W710', 2040, 'Shared Title', null), ('W711', 2040, 'Ｓｈａｒｅｄ  Title', null),
                   ('W712', 2040, 'shared title', null), ('W713', 2041, 'Different Bibliography', 'http://dx.doi.org/10.1/priority'),
                   ('W714', 2040, 'Shared Title', '10.1/priority')
                """);
        jdbc.update("INSERT INTO work_source SELECT work_id, CASE WHEN work_id = 'W714' THEN 'S124' ELSE 'S123' END "
                + "FROM work WHERE work_id BETWEEN 'W710' AND 'W714'");
        jdbc.update("""
                INSERT INTO work_author VALUES ('W710','A1','Alice'), ('W710','A2','Bob'),
                   ('W711','A1','Bob'), ('W711','A2','Alice'), ('W711','A3','Alice'),
                   ('W712','A1','Alice'), ('W712','A2','Bob')
                """);
        var title = paper("Shared Title", "Bob;Alice", "");
        var doi = paper("Shared Title", "Alice;Bob", "https://doi.org/10.1/priority");
        var request = json.createObjectNode().put("kind", "MATCH");
        request.putArray("paperIds").add(title.required("paperId").asText()).add(doi.required("paperId").asText());
        String job = start(request);
        await(job);
        mvc.perform(get("/api/jobs/{id}/items", job).session(admin))
                .andExpect(jsonPath("$.items[0].result.candidates.length()").value(3))
                .andExpect(jsonPath("$.items[0].result.candidates[0].workId").value("W710"))
                .andExpect(jsonPath("$.items[0].result.candidates[1].workId").value("W711"))
                .andExpect(jsonPath("$.items[0].result.candidates[2].workId").value("W712"))
                .andExpect(jsonPath("$.items[0].result.candidates[1].authors").value("Bob;Alice;Alice"))
                .andExpect(jsonPath("$.items[1].result.candidates[0].workId").value("W713"))
                .andExpect(jsonPath("$.items[1].state").value("SUCCEEDED"));
    }

    @Test
    void permitsOnlyOneConcurrentConfirmationOfTheSameWork() throws Exception {
        jdbc.update("INSERT INTO work VALUES ('W720', 2040, 'Contended', '10.1/contended')");
        jdbc.update("INSERT INTO work_source VALUES ('W720', 'S123')");
        var first = paper("First confirmation", "Alice", "10.1/contended");
        var second = paper("Second confirmation", "Alice", "10.1/contended");
        var workers = Executors.newFixedThreadPool(2);
        try {
            var go = new CountDownLatch(1);
            var a = workers.submit(() -> { go.await(); return confirm(first); });
            var b = workers.submit(() -> { go.await(); return confirm(second); });
            go.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        } finally {
            workers.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_paper WHERE matched_work_id = 'W720'", Integer.class)).isEqualTo(1);
    }

    private int confirm(JsonNode paper) throws Exception {
        var body = json.createObjectNode().put("version", paper.required("version").asLong()).put("workId", "W720");
        var response = mvc.perform(http.write(post("/api/papers/{id}/match", paper.required("paperId").asText()), admin, body))
                .andReturn();
        if (response.getResponse().getStatus() == 409) {
            assertThat(http.body(response).required("code").asText()).isEqualTo("WORK_ALREADY_BOUND");
        }
        return response.getResponse().getStatus();
    }

    private JsonNode paper(String title, String authors, String doi) throws Exception {
        var pdf = new MockMultipartFile("file", "batch.pdf", "application/pdf", PDF.getBytes(US_ASCII));
        var upload = multipart("/api/papers").file(pdf).param("sourceId", "S123").param("year", "2040")
                .param("title", title).param("authors", authors).param("doi", doi);
        return http.body(mvc.perform(http.write(upload, admin, null)).andExpect(status().isCreated()).andReturn());
    }

    private String start(JsonNode input) throws Exception {
        return http.body(mvc.perform(http.write(post("/api/jobs"), admin, input))
                .andExpect(status().isAccepted()).andReturn()).required("jobId").asText();
    }

    private int importWorks(String source, int from, int to) throws Exception {
        String job = start(json.createObjectNode().put("kind", "METADATA").put("sourceId", source).put("yearFrom", from).put("yearTo", to));
        await(job);
        return http.body(mvc.perform(get("/api/jobs/{id}/items", job).session(admin)).andReturn())
                .required("items").get(0).required("result").required("imported").asInt();
    }

    private void await(String id) throws Exception {
        for (int attempt = 0; attempt < 150; attempt++) {
            var job = http.body(mvc.perform(get("/api/jobs/{id}", id).session(admin)).andExpect(status().isOk()).andReturn());
            String state = job.required("state").asText();
            if ("SUCCEEDED".equals(state)) return;
            assertThat(state).isIn("QUEUED", "RUNNING");
            Thread.sleep(30);
        }
        throw new AssertionError("Job did not finish: " + id);
    }
}
