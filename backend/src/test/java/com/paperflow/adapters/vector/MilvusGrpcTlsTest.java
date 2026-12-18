package com.paperflow.adapters.vector;

import com.paperflow.vector.VectorIndex;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import io.grpc.stub.StreamObserver;
import io.milvus.grpc.MilvusServiceGrpc;
import io.milvus.grpc.MutationResult;
import io.milvus.grpc.UpsertRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MilvusGrpcTlsTest {
    @Test
    void verifiesServerTrustAndHostNameForTlsUpserts(@TempDir Path temporary) throws Exception {
        var keys = generateServerCertificate(temporary);
        var serverKeys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        serverKeys.init(keys, "fixture-password".toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        var tlsServer = GrpcSslContexts.configure(SslContextBuilder.forServer(serverKeys)).build();
        var tlsClient = GrpcSslContexts.forClient().trustManager(trust).build();
        var server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0)).sslContext(tlsServer)
                .addService(new MilvusServiceGrpc.MilvusServiceImplBase() {
                    @Override public void upsert(UpsertRequest request, StreamObserver<MutationResult> response) {
                        response.onNext(MutationResult.newBuilder().setUpsertCnt(request.getNumRows())
                                .setStatus(io.milvus.grpc.Status.getDefaultInstance()).build());
                        response.onCompleted();
                    }
                }).build().start();
        var rows = List.of(new VectorIndex.Row("p:v3:abcddcba:000000", "p", "", "", 0, "", "text",
                new float[2048], new long[]{0, 0}));
        try (var valid = new MilvusGrpcUpsert(NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(tlsClient).build(), "", "default", "fixture", Duration.ofSeconds(3));
             var wrongHost = new MilvusGrpcUpsert(NettyChannelBuilder.forAddress("127.0.0.1", server.getPort())
                     .sslContext(tlsClient).build(), "", "default", "fixture", Duration.ofSeconds(3))) {
            valid.upsert(rows);
            assertThatThrownBy(() -> wrongHost.upsert(rows)).isInstanceOf(com.paperflow.vector.model.VectorException.class);
        } finally {
            server.shutdownNow();
        }
    }

    private static KeyStore generateServerCertificate(Path temporary) throws Exception {
        var path = temporary.resolve("milvus-test.p12");
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-keyalg", "EC", "-alias", "milvus-test",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "1", "-keystore", path.toString(),
                "-storetype", "PKCS12", "-storepass", "fixture-password").redirectErrorStream(true).start();
        assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).withFailMessage(new String(process.getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8)).isZero();
        var keys = KeyStore.getInstance("PKCS12");
        try (var file = Files.newInputStream(path)) {
            keys.load(file, "fixture-password".toCharArray());
        }
        return keys;
    }
}
