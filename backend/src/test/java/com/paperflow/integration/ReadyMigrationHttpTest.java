package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.ReadyMigration;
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

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class ReadyMigrationHttpTest {
    private static final String CONTENT = """
            [{"type":"footer","text":"Hidden"},{"type":"text","text":"Private migrated body","page_idx":2}]
            """;
    private static WorkspaceFixture fixture;
    @Autowired ReadyMigration migration;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource static void configuration(DynamicPropertyRegistry properties) {
        fixture = WorkspaceFixture.configure(properties);
    }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @Test
    void migratesRegisteredAndLegacyResultsAndIsReadOnlyOnDryRunAndRerun() throws Exception {
        long blockCountBefore = jdbc.queryForObject("SELECT count(*) FROM v2_content_block", Long.class);
        String registered = paper('a', false);
        UUID newArtifact = artifact(registered, "ready-a");
        latest(registered, newArtifact);
        String complete = paper('b', false);
        UUID completeArtifact = artifact(complete, "ready-b");
        latest(complete, completeArtifact);
        seedBlocks(completeArtifact, "Private migrated body");
        legacyReady("old-ready", "legacy-data/content.json");
        write("legacy-data/content.json", CONTENT);
        var ids = List.of(registered, complete, "old-ready", "legacy-001");
        var dry = run(true, ids);
        assertThat(dry).extracting(ReadyMigration.Report::result)
                .containsExactly("WOULD_PUBLISH", "WOULD_PUBLISH", "WOULD_PUBLISH", "UNCHANGED");
        assertThat(pointer(registered)).isNull();
        assertThat(publishAudits(registered)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_content_block", Long.class)).isEqualTo(blockCountBefore + 2);
        var real = run(false, ids);
        assertThat(real).extracting(ReadyMigration.Report::result).containsExactly("PUBLISHED", "PUBLISHED", "PUBLISHED", "UNCHANGED");
        assertThat(real).extracting(ReadyMigration.Report::operationId).containsOnly(real.get(0).operationId());
        assertThat(pointer(registered)).isEqualTo(newArtifact);
        assertThat(pointer(complete)).isEqualTo(completeArtifact);
        assertThat(pointer("old-ready")).isNotNull();
        assertThat(pointer("legacy-001")).isNull();
        assertThat(json.writeValueAsString(real)).doesNotContain("Private migrated body");
        assertThat(run(false, ids)).extracting(ReadyMigration.Report::result).containsOnly("UNCHANGED");
        assertThat(publishAudits(registered)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM v2_content_block", Long.class)).isEqualTo(blockCountBefore + 6);
        checkVisibleText();
    }

    @Test
    void protectsPublishedAndArchivedPapersOnBadInputsThenAllowsRepairRerunAndRestore() throws Exception {
        String published = paper('c', false);
        UUID previous = artifact(published, "published-c");
        jdbc.update("UPDATE v2_paper SET latest_parse_id = ?, published_parse_id = ? WHERE paper_id = ?", previous, previous, published);
        UUID pending = artifact(published, "pending-c");
        latest(published, pending);
        write("pending-c/content.json", "[]");
        String archived = paper('d', true);
        UUID saved = artifact(archived, "archived-d");
        latest(archived, saved);
        Files.delete(fixture.storage().resolve("archived-d/content.json"));
        String mismatch = paper('e', false);
        UUID mismatchId = artifact(mismatch, "mismatch-e");
        latest(mismatch, mismatchId);
        seedBlocks(mismatchId, "Wrong block");
        var ids = List.of(published, archived, mismatch);
        assertThat(run(false, ids)).extracting(ReadyMigration.Report::result)
                .containsExactly("FAILED", "DEFERRED_ARCHIVED", "FAILED");
        assertThat(pointer(published)).isEqualTo(previous);
        assertThat(pointer(archived)).isNull();
        assertThat(pointer(mismatch)).isNull();
        restore(archived, 409, "READY");
        write("pending-c/content.json", CONTENT);
        write("archived-d/content.json", CONTENT);
        assertThat(run(false, List.of(published)).get(0).afterPublished()).isEqualTo(pending);
        restore(archived, 200, "PUBLISHED");
        assertThat(pointer(archived)).isEqualTo(saved);
        assertThat(publishAudits(archived)).isEqualTo(1);
        assertThat(run(false, List.of(published, archived))).extracting(ReadyMigration.Report::result).containsOnly("UNCHANGED");
    }

    @Test void requiresAnAuthorizedAdministrator() {
        assertThatThrownBy(() -> migration.run("unknown-admin", true, List.of("legacy-001"), report -> {}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void checkVisibleText() throws Exception {
        var admin = new WorkspaceHttp(mvc, json).login("integration", "workspace-test-password");
        mvc.perform(get("/api/papers/old-ready/blocks").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].sequence").value(1));
        mvc.perform(get("/api/papers/legacy-001/blocks").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].text").value("Existing published text"));
    }

    private void restore(String id, int status, String expectedStatus) throws Exception {
        var http = new WorkspaceHttp(mvc, json);
        var admin = http.login("integration", "workspace-test-password");
        var request = delete("/api/papers/{id}/archive", id).param("version", "1");
        mvc.perform(http.write(request, admin, null)).andExpect(status().is(status));
        mvc.perform(get("/api/papers/{id}", id).session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(expectedStatus))
                .andExpect(jsonPath("$.archived").value(status != 200));
    }

    private List<ReadyMigration.Report> run(boolean dry, List<String> ids) {
        var reports = new ArrayList<ReadyMigration.Report>();
        migration.run("integration", dry, ids, reports::add);
        return reports;
    }

    private String paper(char code, boolean archived) {
        String id = String.valueOf(code).repeat(64);
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, file_revision, source_id, publication_year, title, authors, original_type, archived_at)
                VALUES (?, false, 1, 'S123', 2025, 'Migration fixture', 'Alice', 'PDF', CASE WHEN ? THEN now() END)
                """, id, archived);
        return id;
    }

    private UUID artifact(String paper, String folder) throws Exception {
        String file = folder + "/content.json";
        write(file, CONTENT);
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO v2_parse_artifact (parse_id, paper_id, file_revision, legacy, storage_path, content_path)
                VALUES (?, ?, 1, false, ?, ?)
                """, id, paper, folder, file);
        return id;
    }

    private void latest(String paper, UUID id) {
        jdbc.update("UPDATE v2_paper SET latest_parse_id = ? WHERE paper_id = ?", id, paper);
    }

    private void legacyReady(String paper, String path) {
        jdbc.update("INSERT INTO v2_paper (paper_id, legacy, file_revision, legacy_status) VALUES (?, true, 0, 'READY')", paper);
        jdbc.update("INSERT INTO text_file (file_id, file_type, file_path) VALUES (?, 'JSON', ?)", paper, path);
    }

    private void seedBlocks(UUID id, String body) {
        jdbc.update("""
                INSERT INTO v2_content_block (parse_id, sequence, block_type, body, page)
                VALUES (?, 0, 'discarded', 'Hidden', 0), (?, 1, 'text', ?, 2)
                """, id, id, body);
    }

    private void write(String relative, String body) throws Exception {
        var path = fixture.storage().resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, body);
    }

    private UUID pointer(String paper) {
        return jdbc.queryForObject("SELECT published_parse_id FROM v2_paper WHERE paper_id = ?", UUID.class, paper);
    }

    private long publishAudits(String paper) {
        return jdbc.queryForObject("SELECT count(*) FROM v2_audit_event WHERE action = 'PAPER_PUBLISH' AND object_id = ?",
                Long.class, paper);
    }
}
