package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.milvus.grpc.DescribeCollectionResponse;
import io.milvus.grpc.DescribeIndexResponse;

import java.util.ArrayList;

final class MilvusGrpcSchema {
    private MilvusGrpcSchema() {}

    static void validate(ObjectMapper json, DescribeCollectionResponse description, DescribeIndexResponse indexes) {
        var schema = description.getSchema();
        var normalized = json.createObjectNode().put("autoId", schema.getAutoID());
        var fields = normalized.putArray("fields");
        schema.getFieldsList().forEach(field -> {
            var node = fields.addObject().put("name", field.getName()).put("type", field.getDataType().name())
                    .put("elementType", field.getElementType().name()).put("autoId", field.getAutoID())
                    .put("primaryKey", field.getIsPrimaryKey());
            var params = node.putObject("params");
            field.getTypeParamsList().forEach(param -> params.put(param.getKey(), param.getValue()));
        });
        boolean analyzer = schema.getFieldsList().stream().filter(field -> field.getName().equals("text"))
                .flatMap(field -> field.getTypeParamsList().stream())
                .anyMatch(param -> param.getKey().equals("enable_analyzer") && Boolean.parseBoolean(param.getValue()));
        if (!analyzer) throw new com.paperflow.vector.model.VectorException(
                "MILVUS_SCHEMA_MISMATCH", "Milvus 集合 text 字段须启用分词器");
        var functions = normalized.putArray("functions");
        schema.getFunctionsList().forEach(function -> {
            var node = functions.addObject().put("type", function.getType().name());
            var inputs = node.putArray("inputFieldNames");
            function.getInputFieldNamesList().forEach(inputs::add);
            var outputs = node.putArray("outputFieldNames");
            function.getOutputFieldNamesList().forEach(outputs::add);
        });
        var metrics = new ArrayList<JsonNode>();
        indexes.getIndexDescriptionsList().forEach(index -> index.getParamsList().stream()
                .filter(param -> "metric_type".equals(param.getKey()))
                .forEach(param -> metrics.add(json.createObjectNode().put("fieldName", index.getFieldName())
                        .put("metricType", param.getValue()))));
        MilvusSchema.validate(normalized, metrics);
    }
}
