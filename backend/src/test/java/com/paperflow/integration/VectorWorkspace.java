package com.paperflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.vector.VectorEmbedding;
import com.paperflow.vector.VectorIndex;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

abstract class VectorWorkspace {
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockBean VectorIndex index;
    @MockBean VectorEmbedding embedding;
    WorkspaceHttp http;
    MockHttpSession admin;
    final AtomicReference<VectorIndex.Row> written = new AtomicReference<>();

    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
        properties.add("PAPERFLOW_VECTOR_ENABLED", () -> true);
        properties.add("MILVUS_COLLECTION_NAME", () -> "vector_test");
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @BeforeEach void setup() throws Exception {
        jdbc.update("DELETE FROM v2_paper_vector");
        jdbc.update("UPDATE v2_paper SET archived_at = NULL, publication_year = 2024 WHERE paper_id = 'legacy-001'");
        http = new WorkspaceHttp(mvc, json);
        admin = http.login("integration", "workspace-test-password");
        when(embedding.embed(any(), anyList())).thenAnswer(call -> {
            List<String> inputs = call.getArgument(1);
            return inputs.stream().map(value -> vector()).toList();
        });
        doAnswer(call -> {
            List<VectorIndex.Row> rows = call.getArgument(0);
            written.set(rows.get(0));
            return null;
        }).when(index).upsert(anyList());
        when(index.search(anyString(), any(), any(), any(), any(), anyInt())).thenAnswer(call -> {
            var row = written.get();
            return List.of(new VectorIndex.Candidate(row.chunk_id(), row.work_id(), row.section_title(), row.text(), 0, 0, .12));
        });
    }

    String start(boolean force) throws Exception {
        return write(post("/api/jobs"), json.valueToTree(Map.of("kind", "VECTORIZE",
                "paperIds", List.of("legacy-001"), "force", force)), 202).path("jobId").asText();
    }

    JsonNode await(String id, String state) throws Exception {
        for (int i = 0; i < 100; i++) {
            var job = get("/api/jobs/" + id);
            if (job.path("state").asText().equals(state)) return job;
            if (List.of("FAILED", "SUCCEEDED", "PARTIAL").contains(job.path("state").asText())) break;
            Thread.sleep(50);
        }
        throw new AssertionError("Expected " + state + " for " + id + ": " + get("/api/jobs/" + id + "/items"));
    }

    JsonNode search() throws Exception {
        return write(post("/api/vector/search"), json.createObjectNode().put("query", "published text"), 200);
    }

    JsonNode get(String path) throws Exception {
        return http.body(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(java.net.URI.create(path))
                .session(admin)).andExpect(status().isOk()).andReturn());
    }

    JsonNode write(MockHttpServletRequestBuilder request, JsonNode data, int code) throws Exception {
        return http.body(mvc.perform(http.write(request, admin, data)).andExpect(status().is(code)).andReturn());
    }

    java.util.UUID publishTestPaper(String paperId, String text) {
        var parsed = java.util.UUID.randomUUID();
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, file_revision, title, authors, source_id, publication_year)
                VALUES (?, false, 1, 'Vector test paper', 'Alice', 'S123', 2024)
                """, paperId);
        jdbc.update("""
                INSERT INTO v2_parse_artifact (parse_id, paper_id, file_revision, legacy, storage_path, content_path)
                VALUES (?, ?, 1, false, 'parsed', 'parsed/blocks.json')
                """, parsed, paperId);
        jdbc.update("UPDATE v2_paper SET published_parse_id = ? WHERE paper_id = ?", parsed, paperId);
        jdbc.update("""
                INSERT INTO v2_content_block (parse_id, sequence, block_type, body, page, attributes)
                VALUES (?, 0, 'text', ?, 0, '{}'::jsonb)
                """, parsed, text);
        return parsed;
    }

    void deleteTestPaper(String paperId, java.util.UUID parsed) {
        jdbc.update("DELETE FROM v2_paper_vector WHERE paper_id = ?", paperId);
        jdbc.update("UPDATE v2_paper SET published_parse_id = NULL WHERE paper_id = ?", paperId);
        jdbc.update("DELETE FROM v2_content_block WHERE parse_id = ?", parsed);
        jdbc.update("DELETE FROM v2_parse_artifact WHERE parse_id = ?", parsed);
        jdbc.update("DELETE FROM v2_paper WHERE paper_id = ?", paperId);
    }

    static float[] vector() {
        float[] vector = new float[2048];
        vector[0] = 1;
        return vector;
    }
}
