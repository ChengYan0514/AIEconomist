package com.paperflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.extraction.CausalBatchRunner;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.main.Paperflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.paperflow.integration.CausalFactPublicationTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class, properties = "paperflow.causal.enabled=true")
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class IndependentCausalPhaseFHttpTest {
    private static WorkspaceFixture workspace;
    private static WorkspaceFixture causal;
    private static JdbcTemplate facts;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate main;
    @Autowired CausalBatchRunner runner;
    @Autowired CausalReadModelRefresher projection;
    private WorkspaceHttp http;
    private MockHttpSession admin;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        workspace = WorkspaceFixture.configure(properties);
        causal = new WorkspaceFixture();
        facts = CausalProjectionParityTest.migrateOwner(causal);
        properties.add("paperflow.causal.db-schema", () -> facts.queryForObject("SELECT current_schema()", String.class));
    }

    @AfterAll
    static void close() {
        if (workspace != null) workspace.close();
        if (causal != null) causal.close();
    }

    @Test
    void recoversReviewedPublicationAndUsesLiveStatsDuringLagAndReportsUnavailable() throws Exception {
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
        forceProjection();
        var run = createReview();
        var draft = http.body(mvc.perform(get("/api/causal/runs/{id}/review", run).session(admin))
                .andExpect(status().isOk()).andReturn());
        stopMainConfirmation();
        try {
            submitReview(run, draft);
            assertThat(runStatus(run)).isEqualTo("PUBLISHING");
            assertThat(facts.queryForObject("SELECT row_count FROM causal_publication_receipt WHERE publication_id=?",
                    Integer.class, run)).isEqualTo(1);
            assertThat(main.queryForObject("SELECT count(*) FROM causal_publication_receipt", Long.class)).isZero();
            assertThat(publishAudits(run)).isZero();
        } finally {
            main.execute("DROP TRIGGER block_causal_confirmation ON v2_causal_run");
        }

        runner.reconcileOnStartup();
        runner.reconcileOnStartup();
        assertThat(runStatus(run)).isEqualTo("SUCCEEDED");
        assertThat(publishAudits(run)).isEqualTo(1);
        assertThat(facts.queryForObject("SELECT revision FROM causal_dataset_revision WHERE id=1", Long.class)).isEqualTo(2);
        assertThat(projection.status().revisionLag()).isEqualTo(1);
        assertLiveStatsAndExport();
        projection.refreshIfChanged();
        var incremental = projection.fields();
        var incrementalGraph = projection.defaultGraph();
        forceProjection();
        assertThat(projection.fields()).isEqualTo(incremental);
        assertThat(projection.defaultGraph()).isEqualTo(incrementalGraph);
        assertUnavailableStatsKeepGraph();
    }

    private String createReview() throws Exception {
        var request = Map.of("target", Map.of("mode", "PAPER_IDS", "paperIds", List.of("legacy-001")),
                "ingestionMode", "STANDARDIZED", "reviewPolicy", "MANUAL_REVIEW");
        var created = http.body(mvc.perform(http.write(post("/api/causal/extractions"), admin, json.valueToTree(request)))
                .andExpect(status().isAccepted()).andReturn());
        String batch = created.path("batchId").asText();
        for (int i = 0; i < 100; i++) {
            var runs = http.body(mvc.perform(get("/api/causal/extractions/{id}", batch).session(admin))
                    .andExpect(status().isOk()).andReturn()).path("runs");
            var run = runs.get(0);
            if ("PENDING_REVIEW".equals(run.path("status").asText())) return run.path("runId").asText();
            Thread.sleep(30);
        }
        throw new AssertionError("Run did not reach manual review");
    }

    private void stopMainConfirmation() {
        main.execute("""
                CREATE FUNCTION block_causal_confirmation() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.status = 'SUCCEEDED' THEN RAISE EXCEPTION 'simulated loss of main confirmation'; END IF;
                    RETURN NEW;
                END;
                $$
                """);
        main.execute("""
                CREATE TRIGGER block_causal_confirmation BEFORE UPDATE ON v2_causal_run
                FOR EACH ROW EXECUTE FUNCTION block_causal_confirmation()
                """);
    }

    private void submitReview(String run, JsonNode draft) throws Exception {
        var payload = json.createObjectNode().set("claims", draft.path("claims"));
        mvc.perform(http.write(post("/api/causal/runs/{id}/review", run), admin, payload))
                .andExpect(status().isInternalServerError());
    }

    private void assertLiveStatsAndExport() throws Exception {
        mvc.perform(get("/api/papers").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.paperId == 'legacy-001')].causalClaimCount").value(3));
        mvc.perform(get("/api/papers").param("causalStatus", "EXTRACTED").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.paperId == 'legacy-001')].causalClaimCount").value(3));
        mvc.perform(get("/api/journals/S123").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.journal.causalClaimCount").value(3));
        var csv = mvc.perform(get("/api/papers/export").param("causalStatus", "EXTRACTED").session(admin))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(csv)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("legacy-001")));
    }

    private void assertUnavailableStatsKeepGraph() throws Exception {
        facts.execute("ALTER TABLE paper_claim_table RENAME TO temporarily_unavailable_claims");
        try {
            mvc.perform(get("/api/papers/legacy-001/blocks").session(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].text").value("Existing published text"));
            var version = main.queryForObject("SELECT record_version FROM v2_paper WHERE paper_id='legacy-001'", Long.class);
            mvc.perform(http.write(post("/api/papers/legacy-001/archive").param("version", version.toString()), admin, null))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(true))
                    .andExpect(jsonPath("$.causalStatus").doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.causalClaimCount").doesNotHaveJsonPath());
            mvc.perform(get("/api/papers").session(admin)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("CAUSAL_DB_UNAVAILABLE"));
            mvc.perform(get("/api/journals").session(admin)).andExpect(status().isServiceUnavailable());
            var csv = mvc.perform(get("/api/papers/export").param("causalStatus", "EXTRACTED").session(admin))
                    .andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(csv)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("CAUSAL_DB_UNAVAILABLE"));
            mvc.perform(get("/api/causal/summary").session(admin)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.version.revision").value(2));
            mvc.perform(get("/api/causal/read-model/status").session(admin)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.sourceAvailable").value(false));
        } finally {
            facts.execute("ALTER TABLE temporarily_unavailable_claims RENAME TO paper_claim_table");
        }
    }

    private String runStatus(String run) {
        return main.queryForObject("SELECT status FROM v2_causal_run WHERE run_id=?", String.class, UUID.fromString(run));
    }

    private long publishAudits(String run) {
        return main.queryForObject("""
                SELECT count(*) FROM v2_audit_event WHERE action='CAUSAL_RUN_PUBLISHED_FROM_REVIEW' AND object_id=?
                """, Long.class, run);
    }

    private void forceProjection() throws Exception {
        mvc.perform(http.write(post("/api/causal/read-model/refresh"), admin, null)).andExpect(status().isOk());
    }
}
