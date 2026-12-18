package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.VectorCompatibility;
import com.paperflow.vector.VectorIndex;
import com.paperflow.vector.model.VectorException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VectorRestAdaptersTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, JsonNode> requests = new ConcurrentHashMap<>();
    private final Map<String, Object> responses = new ConcurrentHashMap<>();
    private HttpServer fixture;
    private VectorConfig config;
    private MilvusRestClient milvus;
    private EmbeddingRestClient embedding;

    @BeforeEach void setup() throws Exception {
        fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/v1/embeddings") && "h2c".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Upgrade"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                requests.put(path, json.readTree(exchange.getRequestBody()));
                byte[] response = json.writeValueAsBytes(responses.getOrDefault(path, Map.of("code", 100)));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        fixture.start();
        URI base = URI.create("http://127.0.0.1:" + fixture.getAddress().getPort());
        var client = HttpClient.newHttpClient();
        milvus = new MilvusRestClient(client, json, Duration.ofSeconds(2), base, "", "", "test_collection");
        embedding = new EmbeddingRestClient(client, json, Duration.ofSeconds(2));
        config = new VectorConfig(true, base + "/v1", "test-embedding", 2048, "");
    }

    @AfterEach void close() { fixture.stop(0); }

    @Test
    void normalizesEmbeddingAndRejectsInvalidDimensionOrNorm() {
        final String path = "/v1/embeddings";
        var first = vector(3, 4);
        responses.put(path, Map.of("data", List.of(Map.of("index", 1, "embedding", vector(0, 1)),
                Map.of("index", 0, "embedding", first))));
        var encoded = embedding.embed(config, List.of("first", "second"));
        assertThat(encoded.get(0)).startsWith(.6f, .8f).hasSize(2048);
        assertThat(encoded.get(1)).startsWith(0f, 1f);
        assertThat(requests.get(path).path("dimensions").asInt()).isEqualTo(2048);
        for (float[] invalid : List.of(new float[2048], new float[]{1f})) {
            responses.put(path, Map.of("data", List.of(Map.of("index", 0, "embedding", invalid))));
            assertThatThrownBy(() -> embedding.embed(config, List.of("invalid"))).isInstanceOf(VectorException.class);
        }
    }

    @Test
    void sendsBm25TextAndDenseQueriesWithRrfAndSafeDeletePrefix() {
        String search = "/v2/vectordb/entities/hybrid_search";
        success(search, List.of(Map.of("id", "x", "work_id", "sample", "section_title", "abstract",
                "text", "Full text", "block_seq", Map.of("Data", Map.of("LongData", Map.of("data", new long[]{4, 8}))), "distance", .03)));
        assertThat(milvus.search("economic growth", vector(1, 0), "S123", 2020, null, 50))
                .containsExactly(new VectorIndex.Candidate("x", "sample", "abstract", "Full text", 4, 8, .03));
        var body = requests.get(search);
        assertThat(body.at("/search/1/data/0").asText()).isEqualTo("economic growth");
        assertThat(body.at("/search/0/data/0").size()).isEqualTo(2048);
        assertThat(body.at("/search/0/params/metric_type").asText()).isEqualTo("COSINE");
        assertThat(body.at("/search/1/params/metric_type").asText()).isEqualTo("BM25");
        assertThat(body.at("/search/0/filter")).isEqualTo(body.at("/search/1/filter"));
        assertThat(body.at("/rerank/params/k").asInt()).isEqualTo(60);
        String delete = "/v2/vectordb/entities/delete";
        success(delete, Map.of("deleteCount", 1));
        milvus.delete("old_collection", List.of("paper_%:v3:1234abcd:"));
        assertThat(requests.get(delete).path("collectionName").asText()).isEqualTo("old_collection");
        assertThat(requests.get(delete).path("filter").asText())
                .contains("work_id == \"paper_%\"", "chunk_id like", "paper\\\\_\\\\%");
    }

    @Test
    void upsertOmitsFunctionFieldAndRequiresCompleteAcknowledgement() {
        String path = "/v2/vectordb/entities/upsert";
        var batch = List.of(new VectorIndex.Row("p:v3:abcdef01:000000", "p", "S123", "", 2024,
                "abstract", "Full text", vector(1, 0), new long[]{1, 2}));
        success(path, Map.of("upsertCount", 1));
        milvus.upsert(batch);
        assertThat(requests.get(path).at("/data/0/dense_vector").size()).isEqualTo(2048);
        assertThat(requests.get(path).at("/data/0/sparse_vector").isMissingNode()).isTrue();
        success(path, Map.of("upsertCount", 0));
        assertThatThrownBy(() -> milvus.upsert(batch)).isInstanceOf(VectorException.class);
    }

    @Test
    void verifiesInCollectionSamplesAgainstEmbeddingModel() throws Exception {
        success("/v2/vectordb/collections/describe", json.readTree("""
                {"autoId":false,"fields":[
                  {"name":"chunk_id","type":"VarChar","primaryKey":true,"params":{"max_length":256}},
                  {"name":"work_id","type":"VarChar","params":{"max_length":64}},
                  {"name":"source_id","type":"VarChar","params":{"max_length":128}},
                  {"name":"doi","type":"VarChar","params":{"max_length":512}},
                  {"name":"section_title","type":"VarChar","params":{"max_length":2048}},
                  {"name":"text","type":"VarChar","params":{"max_length":65535}},
                  {"name":"publication_year","type":"Int64"},
                  {"name":"block_seq","type":"Array","elementType":"Int64","params":{"max_capacity":2}},
                  {"name":"dense_vector","type":"FloatVector","params":{"dim":2048}},
                  {"name":"sparse_vector","type":"SparseFloatVector"}],
                  "functions":[{"type":1,"inputFieldNames":["text"],"outputFieldNames":["sparse_vector"]}],
                  "indexes":[{"indexName":"dense","fieldName":"dense_vector","metricType":"COSINE"}]}
                """));
        success("/v2/vectordb/indexes/list", List.of("dense", "sparse"));
        success("/v2/vectordb/indexes/describe", List.of(Map.of("indexName", "sparse", "fieldName", "sparse_vector", "metricType", "BM25")));
        var service = new VectorCompatibility(milvus, embedding);
        success("/v2/vectordb/entities/query", List.of(Map.of("text", "existing chunk", "dense_vector", vector(1, 0))));
        responses.put("/v1/embeddings", Map.of("data", List.of(Map.of("index", 0, "embedding", vector(8, 0)))));
        service.verify(config);
        assertThat(requests.get("/v2/vectordb/indexes/describe").path("indexName").asText()).isEqualTo("sparse");
        assertThat(requests.get("/v1/embeddings").at("/input/0").asText()).isEqualTo("existing chunk");
        responses.put("/v1/embeddings", Map.of("data", List.of(Map.of("index", 0, "embedding", vector(0, 1)))));
        service.require(config);
        service.invalidate();
        assertThatThrownBy(() -> service.require(config)).hasMessageContaining("0.995");
        success("/v2/vectordb/entities/query", List.of());
        service.verify(config);
    }

    @Test
    void base64MatchesFloatAndRestoresResponseOrder() {
        var floats = List.of(vector(3, -4), vector(1, 7));
        var inputs = List.of("first", "second");
        responses.put("/v1/embeddings", response(floats.get(1), floats.get(0)));
        var expected = embedding.embed(config, inputs);
        responses.put("/v1/embeddings", response(base64(floats.get(1)), base64(floats.get(0))));
        var actual = base64Client().embed(config, inputs);
        for (int i = 0; i < inputs.size(); i++) {
            assertThat(com.paperflow.vector.model.EmbeddingVectors.cosine(actual.get(i), expected.get(i))).isGreaterThanOrEqualTo(.99999);
        }
        assertThat(requests.get("/v1/embeddings").path("encoding_format").asText()).isEqualTo("base64");
    }

    @Test
    void rejectsMalformedBase64InvalidValuesAndIndices() {
        var valid = base64(vector(1, 2));
        var client = base64Client();
        for (var invalid : List.of("bad!", base64(new float[]{1}), base64(vector(Float.NaN, 1)),
                base64(vector(Float.POSITIVE_INFINITY, 1)), base64(vector(0, 0)))) {
            responses.put("/v1/embeddings", response(valid, invalid));
            assertThatThrownBy(() -> client.embed(config, List.of("first", "second"))).isInstanceOf(VectorException.class);
        }
        var row = Map.of("index", 0, "embedding", valid);
        for (var rows : List.of(List.of(row), List.of(row, row), List.of(row, Map.of("index", 2, "embedding", valid)),
                List.of(row, Map.of("index", 1.0, "embedding", valid)))) {
            responses.put("/v1/embeddings", Map.of("data", rows));
            assertThatThrownBy(() -> client.embed(config, List.of("first", "second"))).isInstanceOf(VectorException.class);
        }
    }

    private EmbeddingRestClient base64Client() {
        return new EmbeddingRestClient(HttpClient.newHttpClient(), json, Duration.ofSeconds(2), "base64");
    }

    private static Object response(Object second, Object first) {
        return Map.of("data", List.of(Map.of("index", 1, "embedding", second), Map.of("index", 0, "embedding", first)));
    }

    private static String base64(float[] values) {
        var bytes = java.nio.ByteBuffer.allocate(values.length * Float.BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bytes.asFloatBuffer().put(values);
        return java.util.Base64.getEncoder().encodeToString(bytes.array());
    }

    private void success(String path, Object data) { responses.put(path, Map.of("code", 0, "data", data)); }

    private static float[] vector(float a, float b) {
        float[] vector = new float[2048];
        vector[0] = a;
        vector[1] = b;
        return vector;
    }
}
