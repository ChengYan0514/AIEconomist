package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.files.FileStorage;
import com.paperflow.adapters.files.MineruContent;
import com.paperflow.adapters.files.MineruTasks;
import com.paperflow.adapters.files.MineruDeployment;
import com.paperflow.adapters.files.ParseDirectories;
import com.paperflow.adapters.persistence.library.JournalMapper;
import com.paperflow.adapters.persistence.library.PaperMapper;
import com.paperflow.adapters.persistence.library.RemoteCausalJournalStore;
import com.paperflow.adapters.persistence.library.RemoteCausalPaperStore;
import com.paperflow.adapters.web.AuditAttempt;
import com.paperflow.audit.AuditLog;
import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.fulltext.*;
import org.springframework.beans.factory.annotation.Value;
import com.paperflow.openalex.OpenAlexService;
import com.paperflow.openalex.OpenAlexStore;
import com.paperflow.paper.journal.JournalService;
import com.paperflow.paper.journal.JournalStore;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.library.PaperQueryService;
import com.paperflow.settings.ServiceSettingsService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class WorkspaceConfiguration {
    @Bean
    FileStorage fileStorage(WorkspaceProperties config) {
        return new FileStorage(config.storage());
    }

    @Bean
    PaperService paperService(PaperMapper mapper, FileStorage files, TransactionTemplate transactions,
                              WorkspaceProperties config, AuditLog audit) {
        return new PaperService(mapper, files, transactions, config.openalexSchema(), audit);
    }

    @Bean
    PaperQueryService paperQueries(PaperMapper mapper, CausalFactReader facts, CausalProperties causal,
                                   CausalReadModelStore projection, WorkspaceProperties config,
                                   TransactionTemplate transactions) {
        var store = new RemoteCausalPaperStore(mapper, facts, projection, causal.hasSeparateDatasource());
        return new PaperQueryService(store, config.openalexSchema(), transactions);
    }

    @Bean
    JournalService journalService(JournalMapper mapper, CausalFactReader causalFacts, CausalProperties causal,
                                  WorkspaceProperties config, CausalReadModelStore projection) {
        JournalStore store = new RemoteCausalJournalStore(mapper, causalFacts, projection, causal.hasSeparateDatasource());
        return new JournalService(store, config.openalexSchema());
    }

    @Bean
    OpenAlexService openAlexService(OpenAlexStore store, PaperService papers,
                                   TransactionTemplate transactions, WorkspaceProperties config, AuditLog audit,
                                   @Value("${spring.datasource.hikari.maximum-pool-size:8}") int poolSize) {
        return new OpenAlexService(store, papers, transactions, config.openalexSchema(), audit, poolSize);
    }

    @Bean
    PdfParser pdfParser(FileStorage files, ObjectMapper json, ServiceSettingsService settings,
                        WorkspaceProperties config, MineruProperties mineru) {
        return new MineruTasks(files, json, () -> settings.current().mineru(),
                new MineruDeployment(config.mineruUrl(), mineru.mineruDeploymentVersion(), mineru.mineruInstanceId()),
                mineru.mineruBatchSize(), mineru.mineruConnectTimeout(), mineru.mineruPollTimeout(), mineru.mineruTransferTimeout());
    }

    @Bean
    ParsedContent parsedContent(FileStorage files, ObjectMapper json) {
        return new MineruContent(files, json);
    }

    @Bean
    FullTextService fullTextService(FullTextStore store) {
        return new FullTextService(store);
    }

    @Bean
    ParseStorage parseStorage(FileStorage files, ObjectMapper json) {
        return new ParseDirectories(files, json);
    }

    @Bean
    ParseCache parseCache(FullTextStore store) {
        return new ParseCache(store);
    }

    @Bean
    ParsePublication parsePublication(PaperService papers, FullTextStore store) {
        return new ParsePublication(papers, store);
    }

    @Bean
    AtomicParse atomicParse(PaperService papers, FullTextStore store, PdfParser parser, ParsedContent content,
                            ParseStorage storage, ParseCache cache, ParsePublication publication, TransactionTemplate transactions) {
        return new AtomicParse(papers, store, parser, content, storage, cache, publication, transactions);
    }

    @Bean
    AuditAttempt auditAttempt(AuditLog audit) {
        return new AuditAttempt(audit);
    }
}
