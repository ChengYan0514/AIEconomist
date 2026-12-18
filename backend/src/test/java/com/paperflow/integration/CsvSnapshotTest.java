package com.paperflow.integration;

import com.paperflow.main.Paperflow;
import com.paperflow.library.PaperQueryService;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.library.PaperFilter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.UncheckedIOException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = Paperflow.class)
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CsvSnapshotTest {
    private static WorkspaceFixture fixture;
    @Autowired JdbcTemplate jdbc;
    @Autowired PaperQueryService papers;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) { fixture = WorkspaceFixture.configure(properties); }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @Test
    void cursorKeepsTheFirstSnapshotAcrossFetchBatchesAndClosesOnOutputFailure() {
        seedPapers();
        var filter = new PaperFilter("snapshot", null, null, null, null, false);
        var exported = new ArrayList<PaperCsvRow>();
        assertThat(papers.export(filter, row -> {
            if (exported.isEmpty()) {
                assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("on");
                CompletableFuture.runAsync(this::changePapers).join();
            }
            exported.add(row);
        })).isEqualTo(520);
        assertThat(exported).extracting(PaperCsvRow::paperId).doesNotHaveDuplicates()
                .hasSize(520).startsWith("snapshot-001").endsWith("snapshot-520");
        assertThat(exported.get(518).title()).isEqualTo("Original snapshot");
        assertThatThrownBy(() -> papers.export(filter, row -> { throw new UncheckedIOException(new IOException("closed")); }))
                .isInstanceOf(UncheckedIOException.class);
        var retry = new ArrayList<PaperCsvRow>();
        assertThat(papers.export(filter, retry::add)).isEqualTo(520);
        assertThat(retry).extracting(PaperCsvRow::paperId).doesNotContain("snapshot-520").contains("snapshot-new");
        assertThat(retry).filteredOn(row -> row.paperId().equals("snapshot-519"))
                .extracting(PaperCsvRow::title).containsExactly("Changed snapshot");
    }

    private void seedPapers() {
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, file_revision, title, original_type, updated_at)
                SELECT 'snapshot-' || lpad(n::text, 3, '0'), true, 0, 'Original snapshot', 'PDF', '2025-01-01'
                FROM generate_series(1, 520) n
                """);
    }

    private void changePapers() {
        jdbc.update("UPDATE v2_paper SET title = 'Changed snapshot' WHERE paper_id = 'snapshot-519'");
        jdbc.update("UPDATE v2_paper SET archived_at = now() WHERE paper_id = 'snapshot-520'");
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, file_revision, title, original_type)
                VALUES ('snapshot-new', true, 0, 'Added snapshot', 'PDF')
                """);
    }
}
