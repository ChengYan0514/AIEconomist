package com.paperflow.vector;

import java.util.List;

public interface VectorIndex {
    record Row(String chunk_id, String work_id, String source_id, String doi, long publication_year,
               String section_title, String text, float[] dense_vector, long[] block_seq) {}
    record Sample(String text, float[] vector) {}
    record LegacyChunk(String id, String workId, String sourceId, int year) {}
    record Candidate(String id, String workId, String section, String text, long start, long end, double score) {}

    void upsert(List<Row> rows);
    void delete(String collection, List<String> prefixes);
    List<Sample> samples();
    void checkSchema();
    long count();
    boolean hasWorkIndex();
    List<LegacyChunk> byWork(List<String> keys, int limit);
    List<LegacyChunk> byId(List<String> ids);
    List<LegacyChunk> byPrefix(List<String> prefixes, int limit, String after);
    List<Candidate> search(String query, float[] dense, String sourceId, Integer yearFrom, Integer yearTo, int limit);
}
