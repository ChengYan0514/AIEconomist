package com.paperflow.integration;

import com.paperflow.adapters.persistence.causal.JdbcCausalFactWriter;
import com.paperflow.causal.extraction.CausalExtractionModels.ClaimPayloadRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalFactPublicationTest {
    @Test
    void concurrentWorksShareStandardClaimWithoutLosingEvidence() throws Exception {
        try (var workspace = new WorkspaceFixture()) {
            var jdbc = jdbc(workspace);
            var writer = writer(jdbc);
            var threads = Executors.newFixedThreadPool(2);
            try {
                var first = threads.submit(() -> writer.publishIdempotently(UUID.randomUUID(), "WA", "a",
                        List.of(row("WA", "shared", "cause-1"), row("WA", "shared", "cause-2"))));
                var second = threads.submit(() -> writer.publishIdempotently(UUID.randomUUID(), "WB", "b",
                        List.of(row("WB", "shared", "cause-1"))));
                assertThat(first.get(10, TimeUnit.SECONDS).rowCount()).isEqualTo(2);
                assertThat(second.get(10, TimeUnit.SECONDS).rowCount()).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM claim_table WHERE claim_hash='shared'", Long.class))
                        .isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_claim_table WHERE paper_id IN ('WA','WB')",
                        Long.class)).isEqualTo(3L);
            } finally {
                threads.shutdownNow();
            }
        }
    }

    @Test
    void replaysOriginalCountAndLogsZeroClaimPublish() throws Exception {
        try (var workspace = new WorkspaceFixture()) {
            var jdbc = jdbc(workspace);
            jdbc.execute(new org.springframework.core.io.ClassPathResource("db/causal/V2__causal_projection_change.sql")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
            var writer = writer(jdbc);
            UUID run = UUID.randomUUID();
            writer.publishIdempotently(run, "WA", "first", List.of(row("WA", "hash", "raw")));
            assertThat(writer.publishIdempotently(run, "WA", "first", List.of()).rowCount()).isEqualTo(1);
            assertThatThrownBy(() -> writer.publishIdempotently(run, "WA", "different", List.of()))
                    .hasMessageContaining("PUBLICATION_HASH_CONFLICT");
            writer.publishIdempotently(UUID.randomUUID(), "WB", "empty", List.of());
            assertThat(jdbc.queryForList("SELECT work_id FROM causal_projection_change ORDER BY revision", String.class))
                    .containsExactly("WA", "WB");
            assertThat(jdbc.queryForObject("SELECT cardinality(new_claim_ids) FROM causal_projection_change WHERE work_id='WB'",
                    Integer.class)).isZero();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"40P01", "40001"})
    void retriesTheWholeTransactionAfterAnAbortedRevisionWrite(String state) throws Exception {
        try (var workspace = new WorkspaceFixture()) {
            var jdbc = CausalProjectionParityTest.migrateOwner(workspace);
            jdbc.execute("CREATE SEQUENCE publication_attempts");
            jdbc.execute("""
                    CREATE FUNCTION fail_first_publish() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF nextval('publication_attempts') = 1 THEN RAISE SQLSTATE '%s'; END IF;
                        RETURN NEW;
                    END;
                    $$
                    """.formatted(state));
            jdbc.execute("""
                    CREATE TRIGGER fail_first_publish BEFORE INSERT ON causal_projection_change
                    FOR EACH ROW EXECUTE FUNCTION fail_first_publish()
                    """);
            var run = UUID.randomUUID();
            var writer = writer(jdbc);
            assertThat(writer.publishIdempotently(run, "WA", "new", List.of(row("WA", "retry", "raw"))).rowCount())
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT last_value FROM publication_attempts", Long.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT revision FROM causal_dataset_revision WHERE id=1", Long.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_claim_table WHERE paper_id='WA'", Long.class))
                    .isEqualTo(1);
            assertThat(writer.findReceipt(run).rowCount()).isEqualTo(1);
        }
    }

    static ClaimPayloadRow row(String work, String hash, String cause) {
        return row(work, hash, cause, "RCT", "positive");
    }

    static ClaimPayloadRow row(String work, String hash, String cause, String method, String sign) {
        return new ClaimPayloadRow(work, "Canonical cause", "Canonical effect", hash, "Claim", cause, "Effect",
                sign, "direct", "evidence", method, null, true, null, null, null, null, null);
    }

    static JdbcTemplate jdbc(WorkspaceFixture workspace) {
        return new JdbcTemplate(new DriverManagerDataSource(workspace.jdbcUrl(), workspace.user(), workspace.password()));
    }

    static JdbcCausalFactWriter writer(JdbcTemplate jdbc) {
        return new JdbcCausalFactWriter(jdbc, new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource())));
    }
}
