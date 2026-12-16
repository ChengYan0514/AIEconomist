package com.paperflow.adapters.vector;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.vector.VectorIndex;
import com.paperflow.vector.model.VectorException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

public final class MilvusRestClient implements VectorIndex {
    private static final List<String> SCALARS = List.of("chunk_id", "work_id", "source_id", "publication_year");
    private final VectorHttp http;
    private final String base;
    private final String token;
    private final String collection;

    public MilvusRestClient(HttpClient client, ObjectMapper json, Duration timeout, URI base,
                            String user, String password, String collection) {
        http = new VectorHttp(client, json, timeout);
        this.base = base + "/v2/vectordb/";
        this.token = password.isBlank() ? "" : user + ":" + password;
        this.collection = collection;
    }

    @Override
    public void upsert(List<Row> rows) {
        JsonNode data = call("entities/upsert", Map.of("collectionName", collection, "data", rows));
        if (data.path("upsertCount").asInt(-1) != rows.size()) {
            throw new VectorException("MILVUS_INCOMPLETE_UPSERT", "Milvus 确认的切片数与写入批次不符");
        }
    }

    @Override
    public void delete(String target, List<String> prefixes) {
        if (prefixes.isEmpty()) return;
        var filters = prefixes.stream().map(prefix -> {
            String workId = prefix.substring(0, prefix.length() - ":v3:00000000:".length());
            return "(work_id == " + literal(workId) + " and " + like(prefix) + ")";
        }).toList();
        call("entities/delete", Map.of("collectionName", target, "filter", String.join(" or ", filters)));
    }

    @Override
    public List<Sample> samples() {
        var rows = query("chunk_id != \"\"", 12, List.of("text", "dense_vector"));
        try {
            return StreamSupport.stream(rows.spliterator(), false).map(row ->
                    new Sample(row.path("text").asText(), http.json().convertValue(row.path("dense_vector"), float[].class))).toList();
        } catch (IllegalArgumentException error) {
            throw new VectorException("INVALID_MILVUS_SAMPLE", "Milvus 样本缺少有效的稠密向量");
        }
    }

    @Override
    public void checkSchema() {
        var schema = describe();
        MilvusSchema.validate(schema, completeIndexes(schema));
    }

    @Override
    public long count() {
        Duration timeout = http.timeout().compareTo(Duration.ofSeconds(2)) < 0 ? http.timeout() : Duration.ofSeconds(2);
        var count = call("collections/get_stats", Map.of("collectionName", collection), timeout).path("rowCount");
        if (count.asLong(-1) < 0) throw unavailable();
        return count.asLong();
    }

    @Override
    public boolean hasWorkIndex() {
        return completeIndexes(describe()).stream().anyMatch(index ->
                "work_id".equals(index.path("fieldName").asText())
                        && index.path("state").asText("Finished").equals("Finished"));
    }

    @Override
    public List<LegacyChunk> byWork(List<String> keys, int limit) {
        return scalars("work_id in " + literal(keys), limit);
    }

    @Override
    public List<LegacyChunk> byId(List<String> ids) {
        return scalars("chunk_id in " + literal(ids), ids.size());
    }

    @Override
    public List<LegacyChunk> byPrefix(List<String> prefixes, int limit, String after) {
        String filter = "(" + String.join(" or ", prefixes.stream().map(this::like).toList()) + ")";
        if (after != null) filter += " and chunk_id > " + literal(after);
        return scalars(filter, limit);
    }

    private List<LegacyChunk> scalars(String filter, int limit) {
        var result = new ArrayList<LegacyChunk>();
        for (var row : query(filter, limit, SCALARS)) {
            result.add(new LegacyChunk(row.path("chunk_id").asText(), row.path("work_id").asText(),
                    row.path("source_id").asText(), row.path("publication_year").asInt()));
        }
        return result;
    }

    @Override
    public List<Candidate> search(String query, float[] dense, String sourceId, Integer yearFrom, Integer yearTo, int limit) {
        var filters = new ArrayList<String>();
        if (sourceId != null) filters.add("source_id == " + literal(sourceId));
        if (yearFrom != null) filters.add("publication_year >= " + yearFrom);
        if (yearTo != null) filters.add("publication_year <= " + yearTo);
        String filter = String.join(" and ", filters);
        var searches = List.of(branch("dense_vector", "COSINE", dense, filter, limit),
                branch("sparse_vector", "BM25", query, filter, limit));
        var data = call("entities/hybrid_search", Map.of(
                "collectionName", collection, "search", searches, "limit", limit,
                "outputFields", List.of("chunk_id", "work_id", "section_title", "text", "block_seq"),
                "rerank", Map.of("strategy", "rrf", "params", Map.of("k", 60))));
        if (!data.isArray()) throw unavailable();
        var result = new ArrayList<Candidate>();
        for (var row : data) {
            var sequence = VectorHttp.milvusLongArray(row.path("block_seq"));
            if (sequence.size() != 2 || !sequence.get(0).isIntegralNumber() || !sequence.get(1).isIntegralNumber()) continue;
            result.add(new Candidate(row.path("chunk_id").asText(row.path("id").asText()), row.path("work_id").asText(),
                    row.path("section_title").asText(), row.path("text").asText(), sequence.get(0).asLong(),
                    sequence.get(1).asLong(), row.path("distance").asDouble()));
        }
        return result;
    }

    private static Map<String, Object> branch(String field, String metric, Object value, String filter, int limit) {
        return Map.of("annsField", field, "data", List.of(value), "filter", filter, "limit", limit,
                "metricType", metric, "params", Map.of("metric_type", metric));
    }

    private JsonNode query(String filter, int limit, List<String> fields) {
        var data = call("entities/query", Map.of("collectionName", collection, "filter", filter, "limit", limit,
                "consistencyLevel", "Eventually", "outputFields", fields));
        if (!data.isArray()) throw unavailable();
        return data;
    }

    private List<JsonNode> completeIndexes(JsonNode schema) {
        var indexes = new java.util.LinkedHashMap<String, JsonNode>();
        schema.path("indexes").forEach(index -> indexes.put(index.path("indexName").asText(), index));
        var names = call("indexes/list", Map.of("collectionName", collection));
        if (!names.isArray()) throw unavailable();
        for (var name : names) {
            if (!name.isTextual()) throw unavailable();
            if (indexes.containsKey(name.asText())) continue;
            var details = call("indexes/describe", Map.of("collectionName", collection, "indexName", name.asText()));
            if (!details.isArray()) throw unavailable();
            details.forEach(index -> indexes.put(index.path("indexName").asText(), index));
        }
        return List.copyOf(indexes.values());
    }

    private JsonNode describe() {
        return call("collections/describe", Map.of("collectionName", collection));
    }

    private JsonNode call(String path, Object body) {
        return call(path, body, http.timeout());
    }

    private JsonNode call(String path, Object body, Duration timeout) {
        try {
            var result = http.json().readTree(http.post("MILVUS", base + path, token, body, timeout));
            if (result == null || !result.path("code").isIntegralNumber() || result.path("code").asInt() != 0) throw unavailable();
            return result.path("data");
        } catch (IOException error) {
            throw unavailable();
        }
    }

    private String like(String prefix) {
        return "chunk_id like " + literal(prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
    }

    private String literal(Object value) {
        try {
            return http.json().writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("Milvus 筛选值无效");
        }
    }

    private static VectorException unavailable() {
        return VectorHttp.error("MILVUS", false, false);
    }
}
