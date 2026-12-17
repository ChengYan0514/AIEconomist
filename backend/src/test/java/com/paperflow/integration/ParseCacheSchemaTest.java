package com.paperflow.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class ParseCacheSchemaTest {
    private static final String HASH = "a".repeat(64);
    private static final String FINGERPRINT = "b".repeat(64);

    @Test void upgradesHistoricalSchemaAndEnforcesCacheAndPointerIntegrity() throws Exception {
        try (var fixture = new WorkspaceFixture();
             var connection = DriverManager.getConnection(fixture.jdbcUrl(), fixture.user(), fixture.password())) {
            migrations(fixture, "14").migrate();
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var source = UUID.randomUUID();
            var historical = UUID.randomUUID();
            setupV14(jdbc, source, historical);
            migrations(fixture, "17").migrate();
            assertThat(jdbc.queryForObject("SELECT status FROM v2_paper_read WHERE paper_id = 'legacy-001'", String.class))
                    .isEqualTo("PUBLISHED");
            assertThat(jdbc.queryForObject("SELECT kind FROM v2_job WHERE job_id = ?", String.class, historical)).isEqualTo("PUBLISH");
            constraints(jdbc, source);
        }
    }

    private static Flyway migrations(WorkspaceFixture fixture, String target) {
        return Flyway.configure().dataSource(fixture.jdbcUrl(), fixture.user(), fixture.password())
                .table("v2_flyway_schema_history").baselineOnMigrate(true).baselineVersion("0").target(target).load();
    }

    private static void setupV14(JdbcTemplate jdbc, UUID parse, UUID job) {
        jdbc.update("INSERT INTO v2_admin (username, password_hash, display_name) VALUES ('history-admin', 'unused', 'History administrator')");
        jdbc.update("INSERT INTO v2_job (job_id, kind, username) VALUES (?, 'PUBLISH', 'history-admin')", job);
        jdbc.update("INSERT INTO v2_paper (paper_id, legacy, file_revision) VALUES ('another-legacy', true, 0)");
        jdbc.update("""
                INSERT INTO v2_parse_artifact (parse_id, paper_id, file_revision, legacy, storage_path, content_path)
                VALUES (?, 'legacy-001', 0, true, 'parsed/history', 'parsed/history/content.json')
                """, parse);
        jdbc.update("UPDATE v2_paper SET latest_parse_id = ?, published_parse_id = ? WHERE paper_id = 'legacy-001'", parse, parse);
    }

    private static void constraints(JdbcTemplate jdbc, UUID parse) {
        assertThatThrownBy(() -> jdbc.update("UPDATE v2_parse_artifact SET parser_fingerprint = 'bad' WHERE parse_id = ?", parse))
                .hasMessageContaining("parser_fingerprint_check");
        jdbc.update("UPDATE v2_parse_artifact SET original_sha256 = ?, parser_fingerprint = ? WHERE parse_id = ?", HASH, FINGERPRINT, parse);
        jdbc.update("INSERT INTO v2_parse_cache (original_sha256, parser_fingerprint, parse_id) VALUES (?, ?, ?)", HASH, FINGERPRINT, parse);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO v2_parse_cache VALUES (?, ?, ?, NULL, NULL)", HASH, FINGERPRINT, parse))
                .hasMessageContaining("v2_parse_cache_pkey");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO v2_parse_cache VALUES (?, ?, ?, NULL, NULL)", HASH, "c".repeat(64), parse))
                .hasMessageContaining("foreign key constraint");
        assertThatThrownBy(() -> jdbc.update("UPDATE v2_parse_cache SET owner_token = ?, lease_until = now()", UUID.randomUUID()))
                .hasMessageContaining("check constraint");
        assertThatThrownBy(() -> jdbc.update("UPDATE v2_paper SET published_parse_id = ? WHERE paper_id = 'another-legacy'", parse))
                .hasMessageContaining("v2_paper_published_parse");
    }
}
