package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.vector.EmbeddingRestClient;
import com.paperflow.adapters.vector.MilvusRestClient;
import com.paperflow.adapters.vector.MilvusGrpcUpsert;
import com.paperflow.audit.AuditLog;
import com.paperflow.job.JobAudit;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobNotifications;
import com.paperflow.job.JobStore;
import com.paperflow.settings.ServiceSettings;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.vector.*;
import com.paperflow.vector.model.VectorOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
class VectorConfiguration {
    @Bean
    VectorOptions vectorOptions(
            @Value("${MILVUS_COLLECTION_NAME:sit_chunks_v3}") String collection,
            @Value("${PAPERFLOW_VECTOR_CLAIM_BATCH_SIZE:64}") int claim,
            @Value("${PAPERFLOW_VECTOR_EMBED_BATCH_SIZE:64}") int embedBatch,
            @Value("${PAPERFLOW_VECTOR_EMBED_CONCURRENCY:4}") int embedConcurrency,
            @Value("${PAPERFLOW_VECTOR_UPSERT_BATCH_SIZE:500}") int upsertBatch,
            @Value("${PAPERFLOW_VECTOR_UPSERT_CONCURRENCY:2}") int upsertConcurrency,
            @Value("${PAPERFLOW_VECTOR_SYNC_CONCURRENCY:16}") int syncConcurrency,
            @Value("${PAPERFLOW_VECTOR_CHUNK_TARGET_CHARS:2200}") int target,
            @Value("${PAPERFLOW_VECTOR_CHUNK_OVERLAP_CHARS:300}") int overlap,
            @Value("${PAPERFLOW_VECTOR_TIMEOUT:PT5M}") Duration timeout,
            @Value("${paperflow.vector.sync-batch-size}") int syncBatch,
            @Value("${paperflow.vector.buffer-bytes}") int buffer
    ) {
        return new VectorOptions(collection, claim, embedBatch, embedConcurrency, upsertBatch, upsertConcurrency,
                syncConcurrency, target, overlap, timeout, syncBatch, buffer);
    }

    @Bean
    HttpClient vectorHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Bean
    VectorIndex vectorIndex(HttpClient vectorHttpClient, ObjectMapper json, VectorOptions options,
                            @Value("${MILVUS_URI:http://127.0.0.1:19530}") String uri,
                            @Value("${MILVUS_USER:root}") String user,
                            @Value("${MILVUS_PASSWORD:}") String password,
                            @Value("${paperflow.vector.milvus-token}") String token,
                            @Value("${paperflow.vector.milvus-database}") String database,
                            @Value("${paperflow.vector.milvus-transport}") String transport) {
        String secret = password.strip().replaceFirst("^([\"'])(.*)\\1$", "$2");
        var address = ServiceSettings.parseHttpUri(uri, "Milvus 地址");
        if (!database.matches("[A-Za-z_][A-Za-z_0-9]{0,254}")) throw new IllegalArgumentException("Milvus 数据库名称无效");
        String auth = token.isBlank() && !secret.isBlank() ? user + ":" + secret : token;
        var grpc = switch (transport) {
            case "rest" -> null;
            case "grpc" -> new MilvusGrpcUpsert(address, auth, database, options.collection(), options.timeout());
            default -> throw new IllegalArgumentException("Milvus transport must be rest or grpc");
        };
        return new MilvusRestClient(vectorHttpClient, json, options.timeout(), address, auth, options.collection(), database, grpc);
    }

    @Bean
    VectorEmbedding vectorEmbedding(HttpClient vectorHttpClient, ObjectMapper json, VectorOptions options,
                                    @Value("${paperflow.vector.embedding-encoding}") String encoding) {
        return new EmbeddingRestClient(vectorHttpClient, json, options.timeout(), encoding);
    }

    @Bean
    VectorCompatibility vectorCompatibility(VectorIndex index, VectorEmbedding embedding) {
        return new VectorCompatibility(index, embedding);
    }

    @Bean
    VectorCleanup vectorCleanup(VectorStore store, VectorIndex index, JobJson json, TransactionTemplate transactions, VectorOptions options) {
        return new VectorCleanup(store, index, json, transactions, options.cleanupGraceSeconds());
    }

    @Bean
    VectorPipeline vectorPipeline(VectorStore store, VectorIndex index, VectorEmbedding embedding, VectorOptions options,
                                  VectorCompatibility compatibility, JobJson json) {
        return new VectorPipeline(store, index, embedding, options, compatibility, json);
    }

    @Bean
    VectorSearchService vectorSearchService(VectorStore store, VectorIndex index, VectorEmbedding embedding,
                                            VectorCompatibility compatibility, ServiceSettingsService settings,
                                            VectorOptions options) {
        return new VectorSearchService(store, index, embedding, compatibility, () -> settings.current().vector(), options);
    }

    @Bean
    VectorRemoval vectorRemoval(VectorStore store, VectorCleanup cleanup, VectorSearchService queries,
                                TransactionTemplate transactions, AuditLog audit) {
        return new VectorRemoval(store, cleanup, queries, transactions, audit);
    }

    @Bean
    VectorSyncService vectorSyncService(VectorStore store, JobStore jobs, JobJson json, VectorIndex index,
                                        VectorOptions options, TransactionTemplate transactions, ServiceSettingsService settings) {
        return new VectorSyncService(store, jobs, json, index, options, transactions, () -> settings.current().vector().enabled());
    }

    @Bean
    VectorSubmission vectorSubmission(VectorStore store, JobStore jobs, JobJson json, JobAudit audit,
                                      TransactionTemplate transactions, ServiceSettingsService settings, VectorOptions options,
                                      JobNotifications notifications) {
        return new VectorSubmission(store, jobs, json, audit, transactions,
                () -> settings.current().vector().enabled(), options, notifications);
    }

    @Bean
    VectorJobWorker vectorJobWorker(VectorStore store, JobStore jobs, JobJson json,
                                    TransactionTemplate transactions, VectorOptions options, ServiceSettingsService settings,
                                    VectorPipeline pipeline, VectorSyncService sync, VectorCleanup cleanup) {
        return new VectorJobWorker(store, jobs, json, transactions, options,
                () -> settings.current().vector(), pipeline, sync, cleanup);
    }

    @Bean
    ApplicationListener<ApplicationReadyEvent> vectorSchedule(VectorJobWorker worker,
                                                               @Value("${paperflow.job-delay:1000}") long delay) {
        return event -> worker.start(delay);
    }
}
