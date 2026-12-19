package com.paperflow.integration;

import com.paperflow.adapters.persistence.causal.JdbcCausalReadModelStore;
import com.paperflow.causal.graph.CausalProjection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

import static com.paperflow.integration.CausalFactPublicationTest.*;
import static com.paperflow.integration.CausalProjectionParityTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalProjectionAtomicityTest {
    @Test
    void rejectsAStaleSwapAndRollsBackAllRowsWhenASnapshotWriteFails() throws Exception {
        try (var workspace = new WorkspaceFixture()) {
            var main = migrateMain(workspace);
            var facts = migrateOwner(workspace);
            var store = new JdbcCausalReadModelStore(main,
                    new TransactionTemplate(new DataSourceTransactionManager(main.getDataSource())), workspace.snapshot());
            try (var projection = projection(workspace, main, facts)) {
                var first = projection.refreshNow();
                var stale = new CausalProjection.Update(store.state(), first.revision(), null,
                        List.of(), Map.of(), Map.of(), 0);
                writer(facts).publishIdempotently(UUID.randomUUID(), "W009", "test", List.of(row("W009", "new", "raw")));
                main.execute("ALTER TABLE v2_causal_snapshot ADD CONSTRAINT v2_causal_snapshot_revision_check CHECK (revision <= " + first.revision() + ") NOT VALID");
                assertThatThrownBy(projection::refreshIfChanged).hasMessageContaining("v2_causal_snapshot");
                assertThat(store.state().appliedRevision()).isEqualTo(first.revision());
                assertThat(projection.summary().overview().totalClaimRecords()).isEqualTo(2L);
                assertThat(main.queryForObject("SELECT claim_count FROM v2_causal_paper_stats WHERE work_id='W009'", Long.class))
                        .isEqualTo(2L);
                assertThat(main.queryForObject("SELECT count(*) FROM v2_causal_edge_index", Long.class)).isEqualTo(2L);

                main.execute("ALTER TABLE v2_causal_snapshot DROP CONSTRAINT v2_causal_snapshot_revision_check");
                projection.refreshIfChanged();
                assertThat(store.apply(stale)).isNull();
                assertThat(store.state().appliedRevision()).isEqualTo(first.revision() + 1);
                assertThat(projection.summary().overview().totalClaimRecords()).isEqualTo(3L);
                assertThat(main.queryForObject("SELECT count(*) FROM v2_causal_edge_index", Long.class)).isEqualTo(3L);
            }
        }
    }
}
