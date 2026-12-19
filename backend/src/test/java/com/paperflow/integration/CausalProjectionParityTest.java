package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.persistence.causal.JdbcCausalProjectionSource;
import com.paperflow.adapters.persistence.causal.JdbcCausalReadModelStore;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.causal.graph.CausalRefreshSchedule;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.paperflow.integration.CausalFactPublicationTest.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalProjectionParityTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incrementallyReaggregatesAllEvidenceAndMatchesFullRebuild(boolean separate) throws Exception {
        try (var workspace = new WorkspaceFixture(); var remote = separate ? new WorkspaceFixture() : null) {
            var main = migrateMain(workspace);
            var facts = migrateOwner(separate ? remote : workspace);
            var writer = writer(facts);
            var rows = IntStream.range(0, 20).mapToObj(i -> row("W009", "shared", "raw-" + i,
                    "Method-" + i % 5, i % 2 == 0 ? "positive" : "negative")).toList();
            writer.publishIdempotently(UUID.randomUUID(), "W009", "initial", rows);
            writer.publishIdempotently(UUID.randomUUID(), "WB", "initial", List.of(row("WB", "remove", "replace")));
            writer.publishIdempotently(UUID.randomUUID(), "WC", "initial", List.of(row("WC", "untouched", "untouched")));
            try (var projection = projection(workspace, main, facts)) {
                long initial = projection.refreshNow().revision();
                var before = projection.summary();
                writer.publishIdempotently(UUID.randomUUID(), "WB", "next", List.of(row("WB", "shared", "replace")));
                writer.publishIdempotently(UUID.randomUUID(), "WG", "empty", List.of());
                assertThat(projection.summary()).isEqualTo(before);
                projection.refreshIfChanged();
                assertThat(projection.status().appliedRevision()).isEqualTo(initial + 2);
                assertThat(edgeRevision(main, "untouched", facts)).isEqualTo(initial);
                assertThat(edgeRevision(main, "remove", facts)).isNull();
                assertThat(projection.defaultGraph().edges()).singleElement().satisfies(edge -> {
                    assertThat(edge.recordCount()).isEqualTo(21);
                    assertThat(edge.paperCount()).isEqualTo(2);
                    assertThat(edge.diversity()).isEqualTo(6);
                    assertThat(edge.signBreakdown()).containsEntry("positive", 11L).containsEntry("negative", 10L);
                });
                var incremental = results(main);
                projection.refreshNow();
                assertThat(results(main)).isEqualTo(incremental);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rebuildingRepairsGapsMissingOwnerTableAndIntegrityAndInvalidatesTopicCache(boolean separate) throws Exception {
        try (var workspace = new WorkspaceFixture(); var remote = separate ? new WorkspaceFixture() : null) {
            var main = migrateMain(workspace);
            var facts = migrateOwner(separate ? remote : workspace);
            var writer = writer(facts);
            try (var projection = projection(workspace, main, facts)) {
                projection.refreshNow();
                assertThat(projection.summary().subfields()).contains("Public Economics");
                main.update("UPDATE work_topic SET subfield_name = 'Changed topic' WHERE work_id = 'W009'");
                main.update("UPDATE v2_openalex_topic_revision SET revision = revision + 1 WHERE singleton");
                assertThat(projection.status().pending()).isTrue();
                projection.refreshIfChanged();
                assertThat(projection.summary().subfields()).containsExactly("Changed topic");
                verifyFallbacks(main, facts, projection, writer);
            }
        }
    }

    private static void verifyFallbacks(JdbcTemplate main, JdbcTemplate facts, CausalReadModelRefresher projection,
                                        com.paperflow.causal.extraction.CausalFactWriter writer) {
        writer.publishIdempotently(UUID.randomUUID(), "WA", "new", List.of(row("WA", "new", "raw")));
        facts.update("DELETE FROM causal_projection_change");
        projection.refreshIfChanged();
        assertAllEdgesRebuilt(main, projection);
        main.update("UPDATE v2_causal_paper_stats SET variable_count = -1 WHERE work_id = 'W009'");
        writer.publishIdempotently(UUID.randomUUID(), "WB", "empty", List.of());
        projection.refreshIfChanged();
        assertAllEdgesRebuilt(main, projection);
        assertThat(main.queryForObject("SELECT variable_count FROM v2_causal_paper_stats WHERE work_id='W009'", Long.class))
                .isEqualTo(3);
        facts.execute("DROP TABLE causal_projection_change");
        writer.publishIdempotently(UUID.randomUUID(), "WC", "empty", List.of());
        projection.refreshIfChanged();
        assertAllEdgesRebuilt(main, projection);
        assertThat(facts.queryForObject("SELECT to_regclass('causal_projection_change')::text", String.class)).isNull();
    }

    private static void assertAllEdgesRebuilt(JdbcTemplate main, CausalReadModelRefresher projection) {
        assertThat(main.queryForList("SELECT DISTINCT revision FROM v2_causal_edge_index", Long.class))
                .containsExactly(projection.status().appliedRevision());
    }

    private static Long edgeRevision(JdbcTemplate main, String hash, JdbcTemplate facts) {
        long id = facts.queryForObject("SELECT claim_id FROM claim_table WHERE claim_hash=?", Long.class, hash);
        return main.queryForList("SELECT revision FROM v2_causal_edge_index WHERE claim_id=?", Long.class, id)
                .stream().findFirst().orElse(null);
    }

    private static List<List<String>> results(JdbcTemplate main) {
        return List.of(main.queryForList("""
                        SELECT (to_jsonb(e) - 'revision')::text FROM v2_causal_edge_index e ORDER BY claim_id
                        """, String.class),
                main.queryForList("""
                        SELECT to_jsonb(s)::text FROM v2_causal_paper_stats s ORDER BY work_id
                        """, String.class),
                main.queryForList("""
                        SELECT (payload #- '{version,refreshedAt}')::text FROM v2_causal_snapshot ORDER BY snapshot_key
                        """, String.class));
    }

    static JdbcTemplate migrateMain(WorkspaceFixture fixture) {
        Flyway.configure().dataSource(fixture.jdbcUrl(), fixture.user(), fixture.password())
                .table("v2_flyway_schema_history").baselineOnMigrate(true).baselineVersion("0").load().migrate();
        return jdbc(fixture);
    }

    static JdbcTemplate migrateOwner(WorkspaceFixture fixture) {
        Flyway.configure().dataSource(fixture.jdbcUrl(), fixture.user(), fixture.password()).locations("classpath:db/causal")
                .table("causal_owner_migration_history").baselineOnMigrate(true).baselineVersion("0").load().migrate();
        return jdbc(fixture);
    }

    static CausalReadModelRefresher projection(WorkspaceFixture fixture, JdbcTemplate main, JdbcTemplate facts) {
        return new CausalReadModelRefresher(new JdbcCausalProjectionSource(facts, transactions(facts)),
                new JdbcCausalReadModelStore(main, transactions(main), fixture.snapshot()),
                new ObjectMapper().findAndRegisterModules(), Duration.ofHours(1),
                new CausalRefreshSchedule.Timing(Duration.ofMillis(10), Duration.ofMillis(60)));
    }

    private static TransactionTemplate transactions(JdbcTemplate jdbc) {
        return new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    }
}
