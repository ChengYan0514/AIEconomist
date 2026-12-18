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

import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class, properties = {
        "spring.servlet.multipart.max-file-size=150MB", "CAUSAL_CHAT_API_KEY=test-hidden-key",
        "PAPERFLOW_SETTINGS_SECRET=test-hidden-secret", "MILVUS_TOKEN=test-hidden-token",
        "PAPERFLOW_CLIENT_QA_ENGINE_URL=https://name:test-hidden-user@localhost/v1?token=test-hidden-query"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class ConfigurationHttpTest {

    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private WorkspaceHttp http;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @BeforeEach
    void setup() {
        http = new WorkspaceHttp(mvc, json);
    }

    @AfterAll
    static void stop() {
        if (fixture != null) fixture.close();
    }

    @Test
    void configurationOverviewReportsBoundValuesWithoutCredentials() throws Exception {
        var report = http.body(mvc.perform(get("/api/configuration-overview").session(loginAdmin()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn());
        var items = new HashMap<String, JsonNode>();
        report.path("items").forEach(item -> items.put(item.path("key").asText(), item));
        assertThat(items.get("PAPERFLOW_STORAGE").path("value").asText()).isEqualTo(fixture.storage().toString());
        assertThat(items.get("PAPERFLOW_MINERU_TIMEOUT").path("value").asText()).isEqualTo("10 秒");
        assertThat(items.get("PAPERFLOW_MINERU_GPU").path("source").asText()).isEqualTo("外部进程");
        assertThat(items.get("CAUSAL_CHAT_API_KEY").path("value").asText()).isEqualTo("已设置");
        assertThat(items.get("PAPERFLOW_DB_HOST").path("source").asText()).isEqualTo("未采用");
        assertThat(report.toString()).doesNotContain("test-hidden", "workspace-test-password", fixture.jdbcUrl());
    }

    @Test
    void storageManagementChecksMissingDirectoriesWithoutCreatingThem() throws Exception {
        var report = http.body(mvc.perform(get("/api/storage-management").session(loginAdmin()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn());
        var paths = new HashMap<String, JsonNode>();
        report.path("locations").forEach(item -> paths.put(item.path("id").asText(), item));
        assertThat(paths.get("root").path("totalBytes").asLong()).isPositive();
        if (java.nio.file.Files.isReadable(java.nio.file.Path.of("/proc/self/mountinfo"))) {
            assertThat(paths.get("root").path("mountPoint").asText()).startsWith("/");
        }
        assertThat(paths.get("historicalOriginal").path("path").asText())
                .isEqualTo(fixture.storage().resolve("original/papers/openalex").toString());
        assertThat(paths.get("historicalOriginal").path("state").asText()).isEqualTo("MISSING");
        assertThat(fixture.storage().resolve("original/papers")).doesNotExist();
    }

    private MockHttpSession loginAdmin() throws Exception {
        return http.login("integration", "workspace-test-password");
    }

    @Test
    void databaseOverridesAreVisibleEvenWhenEqualToStartupDefaults() throws Exception {
        var session = loginAdmin();
        var payload = json.readTree("""
                {"mineru":{"url":"http://localhost:18999"},"chat":{"apiKey":"hidden-new-key"}}
                """);
        mvc.perform(http.write(put("/api/service-settings"), session, payload)).andExpect(status().isOk());
        var report = http.body(mvc.perform(get("/api/configuration-overview").session(session))
                .andExpect(status().isOk()).andReturn());
        var saved = new HashMap<String, JsonNode>();
        report.path("items").forEach(item -> {
            if ("数据库".equals(item.path("source").asText())) saved.put(item.path("key").asText(), item);
        });
        assertThat(saved).hasSize(19);
        assertThat(saved.get("PAPERFLOW_MINERU_URL").path("startup").asText()).contains(fixture.mineru());
        assertThat(report.path("warnings").toString()).contains("MinerU");
        assertThat(report.toString()).doesNotContain("hidden-new-key");
    }
}
