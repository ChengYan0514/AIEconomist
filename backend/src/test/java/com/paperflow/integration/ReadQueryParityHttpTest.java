package com.paperflow.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.fulltext.FullTextStore;
import com.paperflow.main.Paperflow;
import com.paperflow.vector.VectorStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.mock.web.MockHttpSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Paperflow.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class ReadQueryParityHttpTest {
    private static WorkspaceFixture fixture;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired FullTextStore fullText;
    @Autowired VectorStore vectors;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    private MockHttpSession session;

    @BeforeEach
    void login() throws Exception {
        session = new WorkspaceHttp(mvc, json).login("integration", "workspace-test-password");
    }

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry properties) { fixture = WorkspaceFixture.configure(properties); }

    @AfterAll static void stop() { if (fixture != null) fixture.close(); }

    @Test
    void listCountAndCsvShareSubstringFiltersAndStableOrderingAcrossArchiveScopes() throws Exception {
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, source_id, publication_year, title, authors, doi,
                                      file_revision, original_type, legacy_status, updated_at, archived_at)
                VALUES ('parity-b', true, 'S123', 2024, 'MiddleWord/论文% Econ', 'Alice', '10.7/AbC_1',
                         0, 'PDF', 'PUBLISHED', '2025-01-01', NULL),
                       ('parity-a', true, 'S123', 2024, 'MiddleWord/论文% Econ', 'Alice', '10.7/AbC_1',
                         0, 'PDF', 'PUBLISHED', '2025-01-01', NULL),
                       ('parity-null', true, 'S123', 2024, 'MiddleWord/论文% Econ', 'Alice', '10.7/AbC_1',
                         0, 'PDF', 'PUBLISHED', NULL, now())
                """);
        for (String query : new String[]{"dleWORD", "/论文%", "7/aBc_", "RITY-"}) {
            assertPaperParity(query, "all", "parity-a", "parity-b", "parity-null");
        }
        assertPaperParity("论文", "false", "parity-a", "parity-b");
        assertPaperParity("论文", "true", "parity-null");
        assertPaperParity("_unmatched", "all");
        assertLatestCausalRunParity();
    }

    private void assertLatestCausalRunParity() throws Exception {
        jdbc.update("""
                INSERT INTO v2_causal_batch (batch_id, ingestion_mode)
                VALUES ('00000000-0000-0000-0000-000000000011', 'RAW'),
                       ('00000000-0000-0000-0000-000000000012', 'RAW')
                """);
        jdbc.update("""
                INSERT INTO v2_causal_run (run_id, batch_id, paper_id, status, updated_at)
                VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000011', 'parity-a', 'FAILED', '2025-01-01'),
                       (gen_random_uuid(), '00000000-0000-0000-0000-000000000012', 'parity-a', 'SUCCEEDED', '2025-01-02'),
                       (gen_random_uuid(), '00000000-0000-0000-0000-000000000012', 'parity-b', 'FAILED', '2025-01-02')
                """);
        assertPaperParity("论文", "all", "EXTRACTED_NO_CAUSAL", new String[]{"parity-a"});
        assertPaperParity("论文", "all", "FAILED", new String[]{"parity-b"});
    }

    private void assertPaperParity(String query, String archived, String... expected) throws Exception {
        assertPaperParity(query, archived, "", expected);
    }

    private void assertPaperParity(String query, String archived, String causal, String[] expected) throws Exception {
        var admin = session;
        var criteria = Map.of("q", query, "archived", archived, "sourceId", "S123", "yearFrom", "2024",
                "status", "PUBLISHED", "causalStatus", causal);
        var entirePage = get("/api/papers").session(admin);
        criteria.forEach((key, value) -> entirePage.param(key, value));
        var resultPage = mvc.perform(entirePage).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(expected.length))
                .andExpect(jsonPath("$.items.length()").value(expected.length));
        for (int i = 0; i < expected.length; i++) {
            resultPage.andExpect(jsonPath("$.items[" + i + "].paperId").value(expected[i]));
        }
        var export = get("/api/papers/export").session(admin);
        criteria.forEach((key, value) -> export.param(key, value));
        for (int page = 0; page < Math.max(1, expected.length); page++) {
            var pageRequest = get("/api/papers").session(admin).param("size", "1").param("page", Integer.toString(page));
            criteria.forEach((key, value) -> pageRequest.param(key, value));
            var result = mvc.perform(pageRequest).andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(expected.length));
            if (expected.length > 0) result.andExpect(jsonPath("$.items[0].paperId").value(expected[page]));
        }
        var started = mvc.perform(export).andExpect(request().asyncStarted()).andReturn();
        var csv = mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(csv.getContentAsString(StandardCharsets.UTF_8).lines().skip(1).map(row -> row.split(",", 2)[0]))
                .containsExactly(expected);
    }

    @Test
    void sourceSearchDeduplicatesIdMatchesAndKeepsDistinctSourcesWithTheSameName() throws Exception {
        jdbc.update("INSERT INTO " + fixture.snapshot() + ".sources VALUES " +
                "('S55', 'Corpus S55 /中文%'), ('S56', 'Corpus S55 /中文%'), ('S57', 'Corpus other')");
        var admin = new WorkspaceHttp(mvc, json).login("integration", "workspace-test-password");
        for (String query : new String[]{"s55", "Rpus s55", "/中文%"}) {
            mvc.perform(get("/api/sources").session(admin).param("q", query)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[0].sourceId").value("S55"))
                    .andExpect(jsonPath("$[1].sourceId").value("S56"));
        }
        jdbc.update("INSERT INTO " + fixture.snapshot() + ".sources " +
                "SELECT 'S8' || lpad(n::text, 2, '0'), 'Shared S55' FROM generate_series(1, 30) n");
        mvc.perform(get("/api/sources").session(admin).param("q", "S55")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(25))
                .andExpect(jsonPath("$[0].sourceId").value("S55"))
                .andExpect(jsonPath("$[24].sourceId").value("S823"));
    }

    @Test
    void causalVariableSearchCountsCauseAndEffectMatchesAndTreatsPunctuationLiterally() throws Exception {
        jdbc.update("""
                INSERT INTO claim_table (claim_id, cause_standard, effect_standard, claim_hash)
                VALUES (601, 'TaxCurve/中文_%', 'Elsewhere', 'tax-a'), (602, 'Elsewhere', 'TaxCurve/中文_%', 'tax-b'),
                       (603, 'TaxCurve/中文XX', 'Elsewhere', 'tax-c')
                """);
        jdbc.update("""
                INSERT INTO paper_claim_table (paper_id, claim_id, sign_of_impact, type_of_relationship,
                    claim, cause, effect, evidence, causal_inference_method, is_main_contribution)
                SELECT 'W-search', id, 'positive', 'direct', 'claim', id || ':' || n, 'effect', 'evidence', 'RCT', true
                FROM (VALUES (601, 3), (602, 2), (603, 8)) AS edges(id, records)
                CROSS JOIN LATERAL generate_series(1, records) AS evidence(n)
                """);
        var http = new WorkspaceHttp(mvc, json);
        mvc.perform(http.write(post("/api/causal/read-model/refresh"), session, null)).andExpect(status().isOk());
        mvc.perform(get("/api/causal/search/variables").session(session).param("q", "xCURVE/中文_%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].variable").value("TaxCurve/中文_%"))
                .andExpect(jsonPath("$[0].occurrences").value(5));
    }

    @Test
    void legacyBlocksKeepOffsetsAttributesReferenceOrderAndVectorInput() throws Exception {
        seedLegacyBlocks();
        var blocks = fullText.legacyBlocks("legacy-001", 10, 0);
        assertThat(blocks).extracting(block -> block.sequence()).containsExactly(0, 2, 4, 8, 10, 11, 14);
        assertThat(fullText.countLegacy("legacy-001")).isEqualTo(7);
        assertThat(fullText.legacyBlocks("legacy-001", 2, 2)).containsExactlyElementsOf(blocks.subList(2, 4));
        assertThat(fullText.legacyBlock("legacy-001", 8)).isEqualTo(blocks.get(3));
        assertThat(json.readTree(blocks.get(1).attributes()).path("titleLevel").asInt()).isEqualTo(2);
        assertThat(blocks.get(2).text()).isEqualTo("Figure caption");
        assertThat(blocks.get(2).imagePath()).isEqualTo("parsed/fig.png");
        assertThat(blocks.get(3).imagePath()).isEqualTo("openalex/table.png");
        assertThat(json.readTree(blocks.get(3).attributes()).path("tableFootnote").asText()).isEqualTo("Table note");
        assertThat(json.readTree(blocks.get(4).attributes()).path("equationFormat").asText()).isEqualTo("latex");
        assertThat(blocks.get(4).text()).isEqualTo("x = y");
        assertThat(blocks.get(5).text()).isEqualTo("Footnote body");
        assertThat(blocks.get(6).text()).isEqualTo("First reference\nSecond reference");
        var input = transactions.execute(status -> {
            var result = new java.util.ArrayList<com.paperflow.vector.model.VectorRows.BlockRow>();
            try (var rows = vectors.blocks(new String[]{"{\"paperId\":\"legacy-001\"}"})) {
                rows.forEachRemaining(result::add);
            }
            return result;
        });
        assertThat(input).extracting(row -> row.sequence()).containsExactly(0L, 2L, 4L, 8L, 10L);
        assertThat(input).extracting(row -> row.text()).containsExactly("Existing published text", "Heading",
                "Figure caption", "Table caption", "x = y");
    }

    private void seedLegacyBlocks() {
        jdbc.update("""
                INSERT INTO block (block_id, file_id, block_seq, block_type, block_text, pdf_page, title_level)
                VALUES ('phase-heading', 'legacy-001', 2, 'title', 'Heading', 1, 2),
                       ('phase-image', 'legacy-001', 4, 'image', '', 1, NULL),
                       ('phase-table', 'legacy-001', 8, 'table', '<table/>', 2, NULL),
                       ('phase-equation', 'legacy-001', 10, 'equation', 'x = y', 2, NULL),
                       ('phase-footnote', 'legacy-001', 11, 'footnote', NULL, 2, NULL),
                       ('phase-discarded', 'legacy-001', 13, 'discarded', 'skip', 2, NULL),
                       ('phase-refs', 'legacy-001', 14, 'references', NULL, 3, NULL)
                """);
        jdbc.update("INSERT INTO block_image VALUES ('phase-image', 'fig.png', 'Figure caption', 'Figure note')");
        jdbc.update("INSERT INTO block_table VALUES ('phase-table', 'openalex/table.png', 'Table caption', 'Table note')");
        jdbc.update("INSERT INTO block_equation VALUES ('phase-equation', 'equation.png', 'latex')");
        jdbc.update("INSERT INTO block_footnote VALUES ('phase-footnote', '1', 'Footnote body')");
        jdbc.update("INSERT INTO block_reference VALUES ('phase-refs', 2, 'Second reference'), ('phase-refs', 1, 'First reference')");
    }
}
