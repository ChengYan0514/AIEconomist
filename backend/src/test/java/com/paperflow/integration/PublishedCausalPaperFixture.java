package com.paperflow.integration;

import org.springframework.jdbc.core.JdbcTemplate;

final class PublishedCausalPaperFixture {
    static String seed(JdbcTemplate jdbc, String workId, String title) {
        String paperId = String.format("%064x", Math.abs((long) workId.hashCode()) + 1000L);
        java.util.UUID parseId = java.util.UUID.randomUUID();
        jdbc.update("""
                INSERT INTO v2_paper (paper_id, legacy, source_id, publication_year, title, authors,
                    original_name, original_path, original_type, original_size, file_revision, matched_work_id)
                VALUES (?, false, 'S123', 2024, ?, 'Tester', 'p.pdf', 'v2/p.pdf', 'PDF', 100, 1, ?)
                """, paperId, title, workId);
        jdbc.update("""
                INSERT INTO v2_parse_artifact (parse_id, paper_id, file_revision, legacy, storage_path, content_path)
                VALUES (?, ?, 1, false, 'v2/parse', 'v2/parse/content.json')
                """, parseId, paperId);
        jdbc.update("UPDATE v2_paper SET latest_parse_id = ?, published_parse_id = ? WHERE paper_id = ?",
                parseId, parseId, paperId);
        jdbc.update("""
                INSERT INTO v2_content_block (parse_id, sequence, block_type, body, page, attributes)
                VALUES (?, 0, 'title', 'Introduction', 0, '{"level": 2}'::jsonb),
                       (?, 1, 'discarded', 'Header noise', 0, '{}'::jsonb),
                       (?, 2, 'text', 'Empirical findings on minimum wage.', 1, '{}'::jsonb)
                """, parseId, parseId, parseId);
        return paperId;
    }

    private PublishedCausalPaperFixture() {}
}
