package com.paperflow.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.DriverManager;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class LegacyPaperTimestampMigrationTest {
    private WorkspaceFixture fixture;

    @AfterEach
    void tearDown() {
        if (fixture != null) fixture.close();
    }

    @Test
    void restoresNullUpdatedAtForUntouchedLegacyRowsWithoutOriginalTimestamps() throws Exception {
        fixture = new WorkspaceFixture();
        try (var connection = DriverManager.getConnection(fixture.jdbcUrl(), fixture.user(), fixture.password())) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.update("""
                    INSERT INTO original_file (
                        file_id, source_id, year, paper_title, authors, original_file_name,
                        original_file_path, original_file_type, file_size, deleted_at, created_at, updated_at
                    ) VALUES (
                        '00000000000000000000000000000001', 'S123', NULL, NULL, NULL,
                        'untitled.pdf', 'original/untitled.pdf', 'PDF', 10, NULL, NULL, NULL
                    )
                    """);
            jdbc.update("INSERT INTO original_file_job VALUES ('00000000000000000000000000000001', 0, 0, NULL)");

            Flyway.configure()
                    .dataSource(fixture.jdbcUrl(), fixture.user(), fixture.password())
                    .table("v2_flyway_schema_history")
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();

            var untitledUpdatedAt = jdbc.queryForObject(
                    "SELECT updated_at FROM v2_paper WHERE paper_id = '00000000000000000000000000000001'",
                    OffsetDateTime.class);
            var datedUpdatedAt = jdbc.queryForObject(
                    "SELECT updated_at FROM v2_paper WHERE paper_id = 'legacy-001'",
                    OffsetDateTime.class);
            assertThat(untitledUpdatedAt).isNull();
            assertThat(datedUpdatedAt).isNotNull();

            var orderedIds = jdbc.queryForList("""
                    SELECT paper_id FROM v2_paper_read
                    WHERE NOT archived
                    ORDER BY updated_at DESC NULLS LAST, paper_id
                    """, String.class);
            assertThat(orderedIds).containsExactly("legacy-001", "00000000000000000000000000000001");

            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO v2_paper (paper_id, legacy, source_id, publication_year, title, authors,
                                          file_revision, original_type, updated_at)
                    VALUES (repeat('9', 64), false, 'S123', 2024, 'Non-legacy paper', 'Alice', 1, 'PDF', NULL)
                    """)).hasMessageContaining("v2_paper_non_legacy_updated_at");
        }
    }
}
