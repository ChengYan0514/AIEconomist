package com.paperflow.adapters.vector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.vector.VectorIndex.Row;
import com.paperflow.vector.model.VectorException;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.milvus.grpc.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class MilvusGrpcUpsert implements AutoCloseable {
    private final ManagedChannel channel;
    private final MilvusServiceGrpc.MilvusServiceBlockingStub stub;
    private final Duration timeout;
    private final String database;
    private final String collection;

    public MilvusGrpcUpsert(URI address, String token, String database, String collection, Duration timeout) {
        this(connect(address), token, database, collection, timeout);
    }

    MilvusGrpcUpsert(ManagedChannel channel, String token, String database, String collection, Duration timeout) {
        this.channel = channel;
        this.database = database;
        this.collection = collection;
        this.timeout = timeout;
        var headers = new Metadata();
        if (!token.isBlank()) {
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                    Base64.getEncoder().encodeToString(token.getBytes(StandardCharsets.UTF_8)));
        }
        stub = MilvusServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static ManagedChannel connect(URI address) {
        boolean tls = "https".equalsIgnoreCase(address.getScheme());
        if ((!tls && !"http".equalsIgnoreCase(address.getScheme())) || address.getHost() == null
                || address.getRawUserInfo() != null || address.getRawQuery() != null || address.getRawFragment() != null
                || (!address.getPath().isEmpty() && !address.getPath().equals("/"))
                || address.getPort() == 0 || address.getPort() > 65535) {
            throw new IllegalArgumentException("Milvus gRPC requires an HTTP or HTTPS host and port");
        }
        int port = address.getPort() < 0 ? (tls ? 443 : 80) : address.getPort();
        var builder = ManagedChannelBuilder.forAddress(address.getHost(), port).disableRetry();
        return (tls ? builder.useTransportSecurity() : builder.usePlaintext()).build();
    }

    void upsert(List<Row> rows) {
        if (rows.isEmpty()) return;
        var request = UpsertRequest.newBuilder().setDbName(database).setCollectionName(collection)
                .setNumRows(rows.size()).addAllFieldsData(MilvusGrpcFields.encode(rows)).build();
        try {
            var response = call().upsert(request);
            if (!response.hasStatus()) throw VectorHttp.error("MILVUS", false, false);
            requireSuccess(response.getStatus());
            if (response.getUpsertCnt() != rows.size() || response.getErrIndexCount() != 0) {
                throw new VectorException("MILVUS_INCOMPLETE_UPSERT", "Milvus 确认的切片数与写入批次不符");
            }
        } catch (StatusRuntimeException error) {
            throw transport(error);
        }
    }

    void checkSchema(ObjectMapper json) {
        try {
            var description = call().describeCollection(DescribeCollectionRequest.newBuilder()
                    .setDbName(database).setCollectionName(collection).build());
            if (!description.hasStatus()) throw VectorHttp.error("MILVUS", false, false);
            requireSuccess(description.getStatus());
            var indexes = call().describeIndex(DescribeIndexRequest.newBuilder()
                    .setDbName(database).setCollectionName(collection).build());
            if (!indexes.hasStatus()) throw VectorHttp.error("MILVUS", false, false);
            requireSuccess(indexes.getStatus());
            MilvusGrpcSchema.validate(json, description, indexes);
        } catch (StatusRuntimeException error) {
            throw transport(error);
        }
    }

    private MilvusServiceGrpc.MilvusServiceBlockingStub call() {
        return stub.withDeadlineAfter(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    private static void requireSuccess(Status status) {
        if (status.getCode() != 0 || status.getErrorCodeValue() != 0) {
            throw VectorHttp.error("MILVUS", false, false);
        }
    }

    private static VectorException transport(StatusRuntimeException error) {
        var code = error.getStatus().getCode();
        return VectorHttp.error("MILVUS", code == io.grpc.Status.Code.DEADLINE_EXCEEDED
                || code == io.grpc.Status.Code.UNAVAILABLE, false);
    }

    @Override public void close() {
        channel.shutdownNow();
    }
}
