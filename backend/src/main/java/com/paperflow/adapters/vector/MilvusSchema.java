package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.vector.VectorIndex.Sample;
import com.paperflow.vector.model.VectorException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

final class MilvusSchema {
    private MilvusSchema() {}

    static List<Sample> samples(ObjectMapper json, JsonNode rows) {
        try {
            return StreamSupport.stream(rows.spliterator(), false).map(row ->
                    new Sample(row.path("text").asText(), json.convertValue(row.path("dense_vector"), float[].class))).toList();
        } catch (IllegalArgumentException error) {
            throw new VectorException("INVALID_MILVUS_SAMPLE", "Milvus 样本缺少有效的稠密向量");
        }
    }

    static void validate(JsonNode schema, List<JsonNode> indexes) {
        var fields = new HashMap<String, JsonNode>();
        schema.path("fields").forEach(field -> fields.put(field.path("name").asText(), field));
        var lengths = Map.of("chunk_id", 256, "work_id", 64, "source_id", 128, "doi", 512, "section_title", 2048, "text", 65535);
        lengths.forEach((name, length) -> {
            var field = fields.get(name);
            require(type(field, "VarChar") && param(field, "max_length").asInt() >= length);
        });
        var primary = fields.get("chunk_id");
        require(primary.path("primaryKey").asBoolean() && !primary.path("autoId").asBoolean()
                && !schema.path("autoId").asBoolean() && !schema.path("autoID").asBoolean());
        require(type(fields.get("publication_year"), "Int64"));
        var sequence = fields.get("block_seq");
        require(type(sequence, "Array") && "Int64".equalsIgnoreCase(sequence.path("elementType").asText())
                && param(sequence, "max_capacity").asInt() >= 2);
        var dense = fields.get("dense_vector");
        require(type(dense, "FloatVector") && param(dense, "dim").asInt() == 2048);
        require(type(fields.get("sparse_vector"), "SparseFloatVector"));
        require(index(indexes, "dense_vector", "COSINE") && index(indexes, "sparse_vector", "BM25"));
        require(StreamSupport.stream(schema.path("functions").spliterator(), false).anyMatch(function -> {
            String type = function.path("type").asText();
            return ("BM25".equalsIgnoreCase(type) || "1".equals(type))
                    && fieldOnly(function.path("inputFieldNames"), "text")
                    && fieldOnly(function.path("outputFieldNames"), "sparse_vector");
        }));
    }

    private static boolean fieldOnly(JsonNode list, String field) {
        return list.isArray() && list.size() == 1 && field.equals(list.get(0).asText());
    }

    private static boolean index(List<JsonNode> indexes, String name, String metric) {
        return indexes.stream().anyMatch(index ->
                name.equals(index.path("fieldName").asText()) && metric.equalsIgnoreCase(index.path("metricType").asText()));
    }

    private static boolean type(JsonNode field, String name) {
        return field != null && name.equalsIgnoreCase(field.path("type").asText());
    }

    private static JsonNode param(JsonNode field, String key) {
        var params = field.path("params");
        if (params.isObject()) return params.path(key);
        for (var item : params) if (key.equals(item.path("key").asText())) return item.path("value");
        return params.path(key);
    }

    private static void require(boolean valid) {
        if (!valid) throw new VectorException("MILVUS_SCHEMA_MISMATCH", "Milvus 集合字段、向量维度或索引不兼容");
    }
}
