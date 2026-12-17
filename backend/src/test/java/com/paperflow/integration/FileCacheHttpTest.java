package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.main.Paperflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class FileCacheHttpTest {
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) { fixture = WorkspaceFixture.configure(properties); }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @Test
    void originalReplacementAndPublishedVersionInvalidateFileValidators() throws Exception {
        var http = new WorkspaceHttp(mvc, json);
        var admin = http.login("integration", "workspace-test-password");
        var uploaded = http.body(mvc.perform(http.write(multipart("/api/papers").file(pdf())
                        .param("sourceId", "S123").param("year", "2024").param("title", "File cache")
                        .param("authors", "Alice"), admin, null)).andExpect(status().isCreated()).andReturn());
        String paper = uploaded.path("paperId").asText();
        String path = "/api/papers/" + paper + "/file";
        String tag = tag(path, admin);
        mvc.perform(head(path).session(admin).header("If-None-Match", "W/" + tag))
                .andExpect(status().isNotModified()).andExpect(header().string("Cache-Control", "private, no-cache"));
        mvc.perform(get(path).session(admin).header("Range", "bytes=0-3"))
                .andExpect(status().isPartialContent()).andExpect(content().string("%PDF"));

        mvc.perform(http.write(multipart(HttpMethod.PUT, path).file(pdf())
                        .param("version", uploaded.path("version").asText()), admin, null)).andExpect(status().isOk());
        assertThat(tag(path, admin)).isNotEqualTo(tag);
        assertVersionedAsset(paper, admin);
    }

    @Test
    void conditionalAssetsRecheckAccountAndPermissionAndLegacyFilesAreNeverStored() throws Exception {
        var http = new WorkspaceHttp(mvc, json);
        var admin = http.login("integration", "workspace-test-password");
        String original = "/api/papers/legacy-001/file";
        mvc.perform(get(original).session(admin).header("If-None-Match", "\"old\""))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("ETag"));
        assertLegacyAssetNoStore(admin);
        var reader = http.activate(admin, "cache.reader", "Reader", "READ_ONLY", "reader-personal-password");
        var other = http.activate(admin, "cache.other", "Other", "READ_ONLY", "other-personal-password");
        String paper = seedVersionedPaper();
        String path = "/api/papers/" + paper + "/blocks/3/asset";
        String tag = tag(path, reader);
        mvc.perform(get(path).session(other).header("If-None-Match", tag))
                .andExpect(status().isOk()).andExpect(header().exists("ETag"));

        mvc.perform(http.update(admin, "cache.reader", "Reader", "RESEARCHER")).andExpect(status().isOk());
        mvc.perform(get(path).session(reader).header("If-None-Match", tag)).andExpect(status().isForbidden());
        mvc.perform(http.write(put("/api/users/cache.other/status"), admin,
                json.createObjectNode().put("status", "DISABLED"))).andExpect(status().isOk());
        mvc.perform(get(path).session(other).header("If-None-Match", tag)).andExpect(status().isUnauthorized());
    }

    private void assertLegacyAssetNoStore(MockHttpSession admin) throws Exception {
        var directory = fixture.storage().resolve("parsed");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("legacy.png"), "legacy image");
        jdbc.update("INSERT INTO block_image (block_id, image_path) VALUES ('legacy-block', 'legacy.png')");
        mvc.perform(get("/api/papers/legacy-001/blocks/0/asset").session(admin).header("If-None-Match", "\"old\""))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("ETag"));
    }

    private String seedVersionedPaper() throws Exception {
        String paper = "f".repeat(64);
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, source_id, publication_year, title, authors,
                                      file_revision, original_type)
                VALUES (?, false, 'S123', 2024, 'Cache policy', 'Alice', 1, 'PDF')
                """, paper);
        publish(paper);
        return paper;
    }

    private void assertVersionedAsset(String paper, MockHttpSession admin) throws Exception {
        publish(paper);
        String path = "/api/papers/" + paper + "/blocks/3/asset";
        String tag = tag(path, admin);
        mvc.perform(get(path).session(admin).header("If-None-Match", tag))
                .andExpect(status().isNotModified()).andExpect(header().string("ETag", tag));
        mvc.perform(get(path).session(admin).header("Range", "bytes=0-2"))
                .andExpect(status().isPartialContent()).andExpect(content().string("ima"));
        publish(paper);
        String publishedTag = tag(path, admin);
        assertThat(publishedTag).isNotEqualTo(tag);
        Files.writeString(fixture.storage().resolve("parsed/cache-" + paper + "/asset.png"), "updated image fixture");
        assertThat(tag(path, admin)).isNotEqualTo(publishedTag);
    }

    private void publish(String paper) throws Exception {
        String directory = "parsed/cache-" + paper;
        var path = fixture.storage().resolve(directory);
        Files.createDirectories(path);
        if (!Files.exists(path.resolve("asset.png"))) Files.writeString(path.resolve("asset.png"), "image fixture");
        var parse = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO v2_parse_artifact (parse_id, paper_id, file_revision, legacy, storage_path, content_path)
                SELECT ?, paper_id, file_revision, false, ?, ?
                FROM v2_paper WHERE paper_id = ?
                """, parse, directory, directory + "/content.json", paper);
        jdbc.update("""
                INSERT INTO v2_content_block (parse_id, sequence, block_type, body, page, image_path)
                VALUES (?, 3, 'image', 'caption', 0, 'asset.png')
                """, parse);
        jdbc.update("UPDATE v2_paper SET latest_parse_id = ?, published_parse_id = ? WHERE paper_id = ?", parse, parse, paper);
    }

    private String tag(String url, MockHttpSession user) throws Exception {
        String etag = mvc.perform(get(url).session(user)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-cache")).andReturn().getResponse().getHeader("ETag");
        assertThat(etag).isNotBlank();
        return etag;
    }

    private MockMultipartFile pdf() {
        return new MockMultipartFile("file", "paper.pdf", "application/pdf",
                WorkspaceFixture.PDF.getBytes(StandardCharsets.UTF_8));
    }
}
