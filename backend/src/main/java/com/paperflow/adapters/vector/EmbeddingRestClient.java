package com.paperflow.adapters.vector;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.VectorEmbedding;
import com.paperflow.vector.model.EmbeddingVectors;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.paperflow.vector.model.VectorOptions.DIMENSION;

public final class EmbeddingRestClient implements VectorEmbedding {
    private final VectorHttp http;

    public EmbeddingRestClient(HttpClient client, ObjectMapper json, Duration timeout) {
        http = new VectorHttp(client, json, timeout);
    }

    @Override
    public List<float[]> embed(VectorConfig config, List<String> texts) {
        byte[] body = http.post("VECTOR_EMBEDDING", config.baseUrl() + "/embeddings", config.apiKey(),
                Map.of("model", config.model(), "input", texts, "dimensions", DIMENSION, "encoding_format", "float"));
        try (JsonParser parser = http.json().createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) throw EmbeddingVectors.invalid();
            float[][] result = new float[texts.size()][];
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                parser.nextToken();
                if ("data".equals(name)) readData(parser, result);
                else parser.skipChildren();
            }
            if (Arrays.stream(result).anyMatch(vector -> vector == null)) throw EmbeddingVectors.invalid();
            return List.of(result);
        } catch (IOException error) {
            throw EmbeddingVectors.invalid();
        }
    }

    private static void readData(JsonParser parser, float[][] result) throws IOException {
        if (!parser.isExpectedStartArrayToken()) throw EmbeddingVectors.invalid();
        while (parser.nextToken() == JsonToken.START_OBJECT) {
            int index = -1;
            float[] vector = null;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                parser.nextToken();
                switch (name) {
                    case "index" -> index = parser.getIntValue();
                    case "embedding" -> vector = readVector(parser);
                    default -> parser.skipChildren();
                }
            }
            if (index < 0 || index >= result.length || result[index] != null || vector == null) throw EmbeddingVectors.invalid();
            result[index] = EmbeddingVectors.normalize(vector);
        }
        if (parser.currentToken() != JsonToken.END_ARRAY) throw EmbeddingVectors.invalid();
    }

    private static float[] readVector(JsonParser parser) throws IOException {
        if (!parser.isExpectedStartArrayToken()) throw EmbeddingVectors.invalid();
        float[] vector = new float[DIMENSION];
        int i = 0;
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
            if (token == null || !token.isNumeric() || i == vector.length) throw EmbeddingVectors.invalid();
            vector[i++] = parser.getFloatValue();
        }
        if (i != vector.length) throw EmbeddingVectors.invalid();
        return vector;
    }
}
