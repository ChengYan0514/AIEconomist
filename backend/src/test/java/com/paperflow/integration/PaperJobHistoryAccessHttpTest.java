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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;


import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class PaperJobHistoryAccessHttpTest {
    private static final String HISTORY = "/api/papers/{paperId}/jobs";
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    private WorkspaceHttp http;
    private MockHttpSession admin;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @BeforeEach
    void signIn() throws Exception {
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
    }

    @Test
    void requiresAValidSessionAndBothPermissionsAndValidatesPagination() throws Exception {
        String legacy = "legacy-001";
        mvc.perform(get(HISTORY, legacy)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        var reader = http.activate(admin, "history.reader", "论文只读用户", "READ_ONLY", "history-reader-password");
        mvc.perform(get("/api/papers/{id}", legacy).session(reader)).andExpect(status().isOk());
        mvc.perform(get(HISTORY, legacy).session(reader)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(head(HISTORY, legacy).session(reader)).andExpect(status().isForbidden());
        var maintainer = http.activate(admin, "history.maintainer", "论文维护用户", "DATA_MAINTAINER", "history-maintainer-password");
        mvc.perform(get(HISTORY, legacy).session(maintainer)).andExpect(status().isOk());
        mvc.perform(get(HISTORY, legacy).session(maintainer).param("page", "-1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mvc.perform(get(HISTORY, legacy).session(maintainer).param("size", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mvc.perform(get(HISTORY, "missing-paper").session(maintainer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAPER_NOT_FOUND"));
    }

    @Test
    void requiresPaperReadEvenWhenTheUserCanReadTasks() throws Exception {
        var role = json.createObjectNode().put("name", "任务查阅").put("description", "");
        role.putArray("permissions").add("JOB_READ");
        var created = mvc.perform(http.write(post("/api/roles"), admin, role)).andExpect(status().isCreated()).andReturn();
        String roleId = http.body(created).path("id").asText();
        var reviewer = http.activate(admin, "history.jobonly", "任务查阅员", roleId, "history-reviewer-password");
        mvc.perform(get("/api/jobs").session(reviewer)).andExpect(status().isOk());
        mvc.perform(get(HISTORY, "legacy-001").session(reviewer)).andExpect(status().isForbidden());
        mvc.perform(head(HISTORY, "legacy-001").session(reviewer)).andExpect(status().isForbidden());

        role.putArray("permissions").add("JOB_READ").add("PAPER_READ");
        role.put("expectedUserCount", 1);
        mvc.perform(http.write(put("/api/roles/{id}", roleId), admin, role)).andExpect(status().isOk());
        mvc.perform(get(HISTORY, "legacy-001").session(reviewer)).andExpect(status().isOk());
        mvc.perform(head(HISTORY, "legacy-001").session(reviewer)).andExpect(status().isOk());
    }

}
