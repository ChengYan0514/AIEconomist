package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.main.Paperflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalProjectionPhaseFHttpTest {
    private static WorkspaceFixture workspace;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate main;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        workspace = WorkspaceFixture.configure(properties);
    }

    @AfterAll
    static void close() {
        if (workspace != null) workspace.close();
    }

    @Test
    void projectsPerWorkStatsAndExposesCompletedProgress() throws Exception {
        var http = new WorkspaceHttp(mvc, json);
        var admin = http.login("integration", "workspace-test-password");
        mvc.perform(http.write(post("/api/causal/read-model/refresh"), admin, null)).andExpect(status().isOk());
        mvc.perform(get("/api/causal/read-model/status").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedRevision").value(1))
                .andExpect(jsonPath("$.revisionLag").value(0))
                .andExpect(jsonPath("$.refreshedAt").exists());
        assertThat(main.queryForMap("SELECT * FROM v2_causal_paper_stats WHERE work_id='W009'"))
                .containsEntry("claim_count", 2L)
                .containsEntry("standard_claim_count", 2L)
                .containsEntry("variable_count", 3L);
    }
}
