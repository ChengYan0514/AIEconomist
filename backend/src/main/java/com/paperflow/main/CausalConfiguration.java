package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.causal.HttpCausalExtractor;
import com.paperflow.adapters.causal.StwCsvLoader;
import com.paperflow.adapters.persistence.JdbcCausalBatchStore;
import com.paperflow.adapters.persistence.JdbcCausalFactReader;
import com.paperflow.adapters.persistence.JdbcCausalFactWriter;
import com.paperflow.adapters.persistence.JdbcCausalOverview;
import com.paperflow.adapters.persistence.JdbcCausalReadModelStore;
import com.paperflow.adapters.persistence.JdbcCausalProjectionSource;
import com.paperflow.audit.AuditLog;
import com.paperflow.causal.extraction.*;
import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalGraphService;
import com.paperflow.causal.graph.CausalOverview;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.causal.graph.CausalProjectionSource;
import com.paperflow.causal.graph.CausalRefreshSchedule;
import com.paperflow.causal.graph.StwVocabulary;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
class CausalConfiguration {
    record CausalDatabase(DataSource dataSource, TransactionTemplate transactions, HikariDataSource writes)
            implements AutoCloseable {
        @Override
        public void close() {
            writes.close();
        }
    }

    @Bean
    CausalDatabase causalDatabase(
            DataSource primary, TransactionTemplate primaryTx, CausalProperties causal,
            @Value("${spring.datasource.url}") String mainUrl,
            @Value("${spring.datasource.username}") String mainUser,
            @Value("${spring.datasource.password:}") String mainPass,
            @Value("${paperflow.causal.db-pool-size}") int poolSize
    ) {
        boolean separate = causal.hasSeparateDatasource();
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(separate ? resolveCausalUrl(causal, mainUrl) : mainUrl);
        cfg.setUsername(causal.dbUser().isBlank() ? mainUser : causal.dbUser());
        cfg.setPassword(!separate || causal.dbPassword().isBlank() ? mainPass : causal.dbPassword());
        cfg.setMaximumPoolSize(poolSize);
        cfg.setPoolName("causal-pool");
        cfg.setInitializationFailTimeout(-1);
        cfg.setMinimumIdle(0);
        var facts = new HikariDataSource(cfg);
        return separate
                ? new CausalDatabase(facts, new TransactionTemplate(new DataSourceTransactionManager(facts)), facts)
                : new CausalDatabase(primary, primaryTx, facts);
    }

    @Bean
    CausalFactReader causalFactReader(CausalDatabase causalDb) {
        return new JdbcCausalFactReader(new JdbcTemplate(causalDb.dataSource()));
    }

    @Bean
    CausalOverview causalOverview(JdbcTemplate jdbc, CausalFactReader facts, CausalProperties causal) {
        return new JdbcCausalOverview(jdbc, facts, causal.hasSeparateDatasource());
    }

    @Bean
    CausalReadModelStore causalReadModelStore(
            JdbcTemplate mainJdbc, TransactionTemplate transactions, WorkspaceProperties workspace
    ) {
        return new JdbcCausalReadModelStore(mainJdbc, transactions, workspace.openalexSchema());
    }

    @Bean
    CausalProjectionSource causalProjectionSource(CausalDatabase database) {
        return new JdbcCausalProjectionSource(new JdbcTemplate(database.dataSource()), database.transactions());
    }

    @Bean
    CausalReadModelRefresher causalReadModelRefresher(
            CausalProjectionSource source, CausalReadModelStore store, ObjectMapper json, CausalProperties causal,
            @Value("${paperflow.causal.refresh-idle-ms}") long idleMs,
            @Value("${paperflow.causal.refresh-max-wait-ms}") long maxWaitMs
    ) {
        var timing = new CausalRefreshSchedule.Timing(Duration.ofMillis(idleMs), Duration.ofMillis(maxWaitMs));
        return new CausalReadModelRefresher(source, store, json, causal.cacheTtl(), timing);
    }

    @Bean
    StwVocabulary stwVocabulary() {
        return StwCsvLoader.loadBundled();
    }

    @Bean
    CausalGraphService causalGraphService(
            CausalFactReader facts, CausalReadModelStore store, CausalReadModelRefresher refresher,
            StwVocabulary stwVocabulary, AuditLog audit
    ) {
        return new CausalGraphService(facts, store, refresher, stwVocabulary, audit);
    }

    @Bean
    HttpCausalExtractor causalExtractor(
            CausalProperties causal, com.paperflow.settings.ServiceSettingsService settings, ObjectMapper json,
            @Value("${paperflow.causal.sse-enabled}") boolean sseEnabled
    ) {
        return new HttpCausalExtractor(settings::current, json, causal.requestTimeout(), sseEnabled);
    }

    @Bean
    CausalBatchStore causalBatchStore(JdbcTemplate mainJdbc, ObjectMapper json) {
        return new JdbcCausalBatchStore(mainJdbc, json);
    }

    @Bean
    CausalFactWriter causalFactWriter(CausalDatabase causalDb) {
        return new JdbcCausalFactWriter(new JdbcTemplate(causalDb.writes()),
                new TransactionTemplate(new DataSourceTransactionManager(causalDb.writes())));
    }

    @Bean
    CausalEventHub causalEventHub() {
        return new CausalEventHub();
    }

    @Bean
    CausalPayloadValidator causalPayloadValidator(ObjectMapper json) {
        return new CausalPayloadValidator(json);
    }

    @Bean
    CausalPublicationExecutor causalPublicationExecutor(CausalBatchStore store, CausalFactWriter writer,
            CausalPayloadValidator validator, CausalReadModelRefresher readModel, CausalEventHub events,
            AuditLog audit, ObjectMapper json, TransactionTemplate transactions) {
        return new CausalPublicationExecutor(store, writer, validator, readModel, events, audit, json, transactions);
    }

    @Bean
    CausalBatchRunner causalBatchRunner(CausalBatchStore store, CausalExtractor extractor, CausalPublicationExecutor publisher,
            AuditLog audit, CausalProperties causal, com.paperflow.settings.ServiceSettingsService settings) {
        return new CausalBatchRunner(store, extractor, publisher, audit, causal.maxConcurrency(), causal.requestTimeout(),
                () -> settings.current().causal().maxCalls());
    }

    @Bean
    CausalReviewService causalReviewService(CausalBatchStore store, CausalPublicationExecutor publisher, CausalPayloadValidator validator,
            TransactionTemplate transactions, AuditLog audit, ObjectMapper json) {
        return new CausalReviewService(store, publisher, validator, transactions, audit, json);
    }

    @Bean
    CausalExtractionService causalExtractionService(
            CausalBatchStore store, CausalExtractor extractor, CausalBatchRunner runner,
            CausalEventHub events, AuditLog audit, TransactionTemplate transactions, ObjectMapper json,
            CausalProperties causal, com.paperflow.settings.ServiceSettingsService settings
    ) {
        return new CausalExtractionService(store, extractor, runner, events, audit, transactions, json,
                () -> settings.current().causal(), causal.maxBatchTargets());
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "paperflow.ready-migration", havingValue = "false", matchIfMissing = true)
    ApplicationRunner causalStartupRunner(CausalBatchRunner runner, CausalReadModelRefresher refresher) {
        return args -> {
            runner.reconcileOnStartup();
            refresher.start(runner::reconcilePublications);
        };
    }

    private static String resolveCausalUrl(CausalProperties causal, String mainUrl) {
        if (!causal.jdbcUrl().isBlank()) return causal.jdbcUrl();
        String host = causal.dbHost().isBlank() ? "localhost" : causal.dbHost();
        String port = causal.dbPort().isBlank() ? "5432" : causal.dbPort();
        String name = causal.dbName().isBlank() ? "openalex" : causal.dbName();
        String schema = causal.dbSchema().isBlank() ? "widi_chengyan" : causal.dbSchema();
        if (causal.dbHost().isBlank() && causal.dbPort().isBlank() && causal.dbName().isBlank() && !causal.dbSchema().isBlank()) {
            return mainUrl.contains("currentSchema=")
                    ? mainUrl.replaceFirst("currentSchema=[^&]+", "currentSchema=" + schema)
                    : mainUrl + (mainUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        }
        return "jdbc:postgresql://" + host + ":" + port + "/" + name + "?currentSchema=" + schema;
    }
}
