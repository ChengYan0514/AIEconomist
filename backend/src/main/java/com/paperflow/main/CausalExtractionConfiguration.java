package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.causal.ExtractorSettings;
import com.paperflow.adapters.causal.HttpCausalExtractor;
import com.paperflow.adapters.persistence.causal.JdbcCausalBatchStore;
import com.paperflow.adapters.persistence.causal.JdbcCausalFactWriter;
import com.paperflow.adapters.web.CausalEventHub;
import com.paperflow.audit.AuditLog;
import com.paperflow.causal.extraction.*;
import com.paperflow.causal.graph.CausalReadModelRefresher;
import com.paperflow.main.CausalConfiguration.CausalDatabase;
import com.paperflow.settings.ServiceSettingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class CausalExtractionConfiguration {
    @Bean
    HttpCausalExtractor causalExtractor(
            CausalProperties causal, ServiceSettingsService settings, ObjectMapper json,
            @Value("${paperflow.causal.sse-enabled}") boolean sseEnabled
    ) {
        return new HttpCausalExtractor(() -> {
            var current = settings.current();
            return new ExtractorSettings(current.causal(), current.chat(), current.embedding());
        }, json, causal.requestTimeout(), sseEnabled);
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
    CausalEventHub causalEventHub(CausalBatchStore store) {
        return new CausalEventHub(store);
    }

    @Bean
    CausalRunJson causalRunJson(ObjectMapper json) {
        return new CausalRunJson(json);
    }

    @Bean
    CausalRunUpdates causalRunUpdates(CausalBatchStore store, CausalRunEvents events, CausalPayloadValidator validator,
                                     CausalRunJson json, AuditLog audit, TransactionTemplate transactions) {
        return new CausalRunUpdates(store, events, validator, json, audit, transactions);
    }

    @Bean
    CausalPayloadValidator causalPayloadValidator(ObjectMapper json) {
        return new CausalPayloadValidator(json);
    }

    @Bean
    CausalPublicationExecutor causalPublicationExecutor(CausalBatchStore store, CausalFactWriter writer,
            CausalPayloadValidator validator, CausalReadModelRefresher readModel, CausalRunEvents events,
            AuditLog audit, CausalRunJson json, TransactionTemplate transactions) {
        return new CausalPublicationExecutor(store, writer, validator, readModel, events, audit, json, transactions);
    }

    @Bean
    CausalBatchRunner causalBatchRunner(CausalBatchStore store, CausalExtractor extractor, CausalPublicationExecutor publisher,
            CausalRunUpdates updates, CausalPayloadValidator validator, CausalProperties causal, ServiceSettingsService settings) {
        return new CausalBatchRunner(store, extractor, publisher, updates, validator, causal.maxConcurrency(), causal.requestTimeout(),
                () -> settings.current().causal().maxCalls());
    }

    @Bean
    CausalReviewService causalReviewService(CausalBatchStore store, CausalPublicationExecutor publisher, CausalPayloadValidator validator,
            TransactionTemplate transactions, AuditLog audit, CausalRunJson json, CausalRunEvents events) {
        return new CausalReviewService(store, publisher, validator, transactions, audit, json, events);
    }

    @Bean
    CausalExtractionService causalExtractionService(
            CausalBatchStore store, CausalExtractor extractor, CausalBatchRunner runner,
            AuditLog audit, TransactionTemplate transactions, CausalRunJson json,
            CausalProperties causal, ServiceSettingsService settings
    ) {
        return new CausalExtractionService(store, extractor, runner, audit, transactions, json, () -> {
            var current = settings.current().causal();
            return new CausalExtractionService.CausalConfig(current.enabled(), current.defaultMode(), current.maxCalls());
        }, causal.maxBatchTargets());
    }

    @Bean
    ApplicationRunner causalStartupRunner(CausalBatchRunner runner, CausalReadModelRefresher refresher) {
        return args -> {
            runner.reconcileOnStartup();
            refresher.start(runner::reconcilePublications);
        };
    }
}
