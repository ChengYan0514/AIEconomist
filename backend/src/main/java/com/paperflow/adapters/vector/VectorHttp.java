package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.paperflow.vector.model.VectorException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

record VectorHttp(HttpClient client, ObjectMapper json, Duration timeout) {
    byte[] post(String service, String url, String token, Object body) {
        return post(service, url, token, body, timeout);
    }

    byte[] post(String service, String url, String token, Object body, Duration operationTimeout) {
        try {
            URI endpoint = URI.create(url);
            var builder = HttpRequest.newBuilder(endpoint).timeout(operationTimeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            if ("VECTOR_EMBEDDING".equals(service) && "http".equalsIgnoreCase(endpoint.getScheme())) {
                // Some vLLM deployments lose the POST body when Java offers an h2c upgrade.
                builder.version(HttpClient.Version.HTTP_1_1);
            }
            if (!token.isBlank()) builder.header("Authorization", "Bearer " + token);
            if ("MILVUS".equals(service)) builder.header("Accept-Type-Allow-Int64", "true");
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int code = response.statusCode();
            if (code != 200) {
                throw error(service, code >= 500 || code == 408 || code == 429, code == 400 || code == 413 || code == 422);
            }
            return response.body();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw error(service, false, false);
        } catch (IOException error) {
            throw error(service, true, false);
        } catch (IllegalArgumentException error) {
            throw error(service, false, false);
        }
    }

    JsonNode milvus(String url, String token, String database, java.util.Map<String, ?> body, Duration duration) {
        try {
            var request = new java.util.HashMap<String, Object>(body);
            request.put("dbName", database);
            var result = json.readTree(post("MILVUS", url, token, request, duration));
            if (result != null && result.path("code").isIntegralNumber() && result.path("code").asLong() == 0) {
                return result.path("data");
            }
        } catch (IOException failure) {
            throw error("MILVUS", false, false);
        }
        throw error("MILVUS", false, false);
    }

    String literal(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IllegalArgumentException("Milvus 筛选值无效");
        }
    }

    static JsonNode milvusLongArray(JsonNode field) {
        if (field.isArray()) return field;
        var array = field.at("/longData/data");
        if (array.isArray()) return array;
        return field.at("/Data/LongData/data");
    }

    static VectorException error(String service, boolean transientFailure, boolean inputFailure) {
        String label = service.equals("MILVUS") ? "Milvus" : "向量嵌入服务";
        return new VectorException(service + "_UNAVAILABLE", label + " 请求失败", transientFailure, inputFailure);
    }
}
