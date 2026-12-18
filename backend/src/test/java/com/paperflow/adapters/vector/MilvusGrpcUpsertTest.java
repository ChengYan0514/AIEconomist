package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.vector.VectorIndex;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.milvus.grpc.*;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;

class MilvusGrpcUpsertTest {
    @Test
    void verifiesSchemaDatabaseAndAuthAndSendsBm25InputThroughUpsert() throws Exception {
        var fixture = new MilvusMock();
        var auth = new AtomicReference<String>();
        var server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                .addService(fixture).intercept(new ServerInterceptor() {
                    @Override public <R, S> ServerCall.Listener<R> interceptCall(
                            ServerCall<R, S> call, Metadata headers, ServerCallHandler<R, S> next) {
                        auth.set(headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)));
                        return next.startCall(call, headers);
                    }
                }).build().start();
        var address = URI.create("http://127.0.0.1:" + server.getPort());
        try (var milvus = new MilvusGrpcUpsert(address, "user:fixture-token", "fixture_db", "fixture", Duration.ofSeconds(3))) {
            milvus.checkSchema(new ObjectMapper());
            milvus.upsert(rows());
            var request = fixture.requests.get(0);
            assertThat(request.getDbName()).isEqualTo("fixture_db");
            assertThat(request.getCollectionName()).isEqualTo("fixture");
            assertThat(request.getNumRows()).isEqualTo(1);
            assertThat(new String(Base64.getDecoder().decode(auth.get()), java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo("user:fixture-token");
            verifyColumns(request);
            verifyTimeoutAndRetry(milvus, fixture);
            fixture.result = MutationResult.newBuilder().setStatus(io.milvus.grpc.Status.getDefaultInstance()).build();
            assertThatThrownBy(() -> milvus.upsert(rows())).hasMessageContaining("切片数");
            fixture.result = MutationResult.newBuilder().setStatus(io.milvus.grpc.Status.newBuilder().setCode(99))
                    .setUpsertCnt(1).build();
            assertThatThrownBy(() -> milvus.upsert(rows())).hasMessageContaining("请求失败");
            fixture.schema = fixture.schema.toBuilder().clearFunctions().build();
            assertThatThrownBy(() -> milvus.checkSchema(new ObjectMapper())).hasMessageContaining("集合字段");
        } finally {
            server.shutdownNow();
        }
    }

    @Test
    void rejectsRestPathAsGrpcAddress() {
        assertThatIllegalArgumentException().isThrownBy(() -> new MilvusGrpcUpsert(
                URI.create("https://localhost:19530/v2"), "", "default", "fixture", Duration.ofSeconds(1)));
    }

    private static void verifyTimeoutAndRetry(MilvusGrpcUpsert milvus, MilvusMock fixture) {
        fixture.timeoutOnce = true;
        assertThatThrownBy(() -> milvus.upsert(rows()))
                .isInstanceOfSatisfying(com.paperflow.vector.model.VectorException.class,
                        error -> assertThat(error.transientFailure()).isTrue());
        milvus.upsert(rows());
        assertThat(fixture.requests.get(1).toByteArray()).containsExactly(fixture.requests.get(2).toByteArray());
    }

    private static void verifyColumns(UpsertRequest request) {
        var fields = request.getFieldsDataList().stream().collect(Collectors.toMap(FieldData::getFieldName, field -> field));
        assertThat(fields).doesNotContainKey("sparse_vector");
        assertThat(fields.get("text").getScalars().getStringData().getDataList()).containsExactly("BM25 text");
        assertThat(fields.get("chunk_id").getScalars().getStringData().getDataList()).containsExactly("p:v3:abcd1234:000005");
        assertThat(fields.get("block_seq").getScalars().getArrayData().getData(0).getLongData().getDataList())
                .containsExactly(2L, 9L);
        assertThat(fields.get("dense_vector").getVectors().getFloatVector().getDataCount()).isEqualTo(2048);
    }

    private static List<VectorIndex.Row> rows() {
        var dense = new float[2048];
        dense[0] = 1;
        return List.of(new VectorIndex.Row("p:v3:abcd1234:000005", "p", "S1", "", 2024, "abstract", "BM25 text", dense,
                new long[]{2, 9}));
    }

    private static final class MilvusMock extends MilvusServiceGrpc.MilvusServiceImplBase {
        final List<UpsertRequest> requests = new CopyOnWriteArrayList<>();
        volatile CollectionSchema schema = schema();
        volatile boolean timeoutOnce;
        volatile MutationResult result = MutationResult.newBuilder().setStatus(io.milvus.grpc.Status.getDefaultInstance())
                .setUpsertCnt(1).build();

        @Override public void upsert(UpsertRequest request, StreamObserver<MutationResult> response) {
            requests.add(request);
            if (timeoutOnce) {
                timeoutOnce = false;
                response.onError(io.grpc.Status.DEADLINE_EXCEEDED.asRuntimeException());
            } else {
                answer(response, result);
            }
        }

        @Override public void describeCollection(DescribeCollectionRequest request, StreamObserver<DescribeCollectionResponse> response) {
            assertThat(request.getDbName()).isEqualTo("fixture_db");
            assertThat(request.getCollectionName()).isEqualTo("fixture");
            answer(response, DescribeCollectionResponse.newBuilder().setStatus(io.milvus.grpc.Status.getDefaultInstance())
                    .setSchema(schema).build());
        }

        @Override public void describeIndex(DescribeIndexRequest request, StreamObserver<DescribeIndexResponse> response) {
            assertThat(request.getDbName()).isEqualTo("fixture_db");
            answer(response, DescribeIndexResponse.newBuilder().setStatus(io.milvus.grpc.Status.getDefaultInstance())
                    .addIndexDescriptions(index("dense_vector", "COSINE")).addIndexDescriptions(index("sparse_vector", "BM25")).build());
        }

        private static CollectionSchema schema() {
            var schema = CollectionSchema.newBuilder();
            Map.of("chunk_id", 256, "work_id", 64, "source_id", 128, "doi", 512, "section_title", 2048, "text", 65535)
                    .forEach((name, size) -> schema.addFields(FieldSchema.newBuilder().setName(name).setDataType(DataType.VarChar)
                            .setIsPrimaryKey(name.equals("chunk_id")).addTypeParams(param("max_length", size.toString()))
                            .addTypeParams(param("enable_analyzer", Boolean.toString(name.equals("text"))))));
            return schema.addFields(FieldSchema.newBuilder().setName("publication_year").setDataType(DataType.Int64))
                    .addFields(FieldSchema.newBuilder().setName("block_seq").setDataType(DataType.Array).setElementType(DataType.Int64)
                            .addTypeParams(param("max_capacity", "2")))
                    .addFields(FieldSchema.newBuilder().setName("dense_vector").setDataType(DataType.FloatVector)
                            .addTypeParams(param("dim", "2048")))
                    .addFields(FieldSchema.newBuilder().setName("sparse_vector").setDataType(DataType.SparseFloatVector))
                    .addFunctions(FunctionSchema.newBuilder().setType(FunctionType.BM25)
                            .addInputFieldNames("text").addOutputFieldNames("sparse_vector")).build();
        }

        private static IndexDescription index(String field, String metric) {
            return IndexDescription.newBuilder().setFieldName(field).addParams(param("metric_type", metric)).build();
        }

        private static KeyValuePair param(String key, String value) {
            return KeyValuePair.newBuilder().setKey(key).setValue(value).build();
        }

        private static <T> void answer(StreamObserver<T> observer, T value) {
            observer.onNext(value);
            observer.onCompleted();
        }
    }
}
