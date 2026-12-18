package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.files.FileStorage;
import com.paperflow.adapters.files.MineruContent;
import com.paperflow.adapters.files.MineruTasks;
import com.paperflow.adapters.files.MineruDeployment;
import com.paperflow.adapters.files.ParseDirectories;
import com.paperflow.adapters.files.ZipOriginalArchive;
import com.paperflow.adapters.persistence.JournalMapper;
import com.paperflow.adapters.persistence.PaperMapper;
import com.paperflow.adapters.persistence.RemoteCausalJournalStore;
import com.paperflow.adapters.persistence.RemoteCausalPaperStore;
import com.paperflow.adapters.web.AuditAttempt;
import com.paperflow.audit.AuditLog;
import com.paperflow.causal.graph.CausalFactReader;
import com.paperflow.causal.graph.CausalReadModelStore;
import com.paperflow.fulltext.*;
import com.paperflow.job.ParseJobs;
import com.paperflow.job.JobAudit;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobService;
import com.paperflow.job.JobStore;
import com.paperflow.job.JobWorker;
import com.paperflow.job.JobRunner;
import com.paperflow.job.JobNotifications;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.EventListener;
import com.paperflow.openalex.OpenAlexService;
import com.paperflow.openalex.OpenAlexStore;
import com.paperflow.original.OriginalArchive;
import com.paperflow.original.OriginalImports;
import com.paperflow.paper.journal.JournalService;
import com.paperflow.paper.journal.JournalStore;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.manage.PaperStore;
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
    PaperService paperService(PaperMapper mapper, CausalFactReader causalFacts, CausalProperties causal,
                              CausalReadModelStore projection,
                              FileStorage files, TransactionTemplate transactions,
                              WorkspaceProperties config, AuditLog audit) {
        PaperStore store = new RemoteCausalPaperStore(mapper, causalFacts, projection, causal.hasSeparateDatasource());
        return new PaperService(store, files, transactions, config.openalexSchema(), audit);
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
    ParseJobs parseJobs(JobStore jobs, JobJson json, PdfParser parser, AtomicParse atomic, TransactionTemplate transactions, JobAudit audit) {
        return new ParseJobs(jobs, json, parser, atomic, transactions, audit);
    }

    @Bean
    ReadyMigration readyMigration(PaperService papers, FullTextStore store, ParsedContent content, ParseStorage storage,
                                  ParsePublication publication, TransactionTemplate transactions, AuditLog audit,
                                  com.paperflow.account.Accounts accounts) {
        return new ReadyMigration(papers, store, content, storage, publication, transactions, audit, accounts);
    }

    @Bean
    OriginalArchive originalArchive(FileStorage files) {
        return new ZipOriginalArchive(files);
    }

    @Bean
    JobJson jobJson(ObjectMapper mapper) {
        return new JobJson(mapper);
    }

    @Bean
    AuditAttempt auditAttempt(AuditLog audit) {
        return new AuditAttempt(audit);
    }

    @Bean
    JobAudit jobAudit(AuditLog audit) {
        return new JobAudit(audit);
    }

    @Bean
    JobNotifications jobNotifications(ApplicationEventPublisher events) {
        return new JobNotifications(events);
    }

    @Bean
    JobService jobService(JobStore jobs, PaperService papers, JobJson json, TransactionTemplate transactions,
                          JobAudit audit, JobNotifications notifications, ParseJobs parsing) {
        return new JobService(jobs, papers, json, transactions, audit, notifications, parsing);
    }

    @Bean
    OriginalImports originalImports(OriginalArchive archive, JobService jobs, JobJson json, PaperService papers) {
        return new OriginalImports(archive, jobs, json, papers);
    }

    @Bean
    JobWorker jobWorker(JobStore jobs, JobJson json, OriginalImports originals, ParseJobs parsing,
                        OpenAlexService openAlex, TransactionTemplate transactions, JobAudit audit) {
        return new JobWorker(jobs, json, originals, parsing, openAlex, transactions, audit);
    }

    @Bean
    JobRunner jobRunner(JobStore jobs, JobWorker worker, JobAudit audit, TransactionTemplate transactions,
                        MineruProperties mineru, ParseStorage storage, ServiceSettingsService settings) {
        return new JobRunner(jobs, worker, audit, transactions, () -> settings.current().mineru().timeout(),
                storage::canStage, mineru.mineruInFlight());
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "paperflow.ready-migration", havingValue = "false", matchIfMissing = true)
    ApplicationListener<ApplicationReadyEvent> startJobs(JobRunner runner, OriginalImports originals,
                                                          @Value("${paperflow.job-fallback-delay}") long delay, ParseStorage storage, FullTextStore text) {
        return event -> runner.start(delay, () -> {
            originals.cleanup();
            storage.clean(text::referencesDirectory);
        });
    }

    @Bean
    JobWakeup jobWakeup(JobRunner runner, com.paperflow.vector.VectorJobWorker vectors) {
        return new JobWakeup(runner, vectors);
    }

    record JobWakeup(JobRunner runner, com.paperflow.vector.VectorJobWorker vectors) {
        @EventListener
        void queued(JobNotifications.Queued event) {
            runner.notify(event.kind());
            vectors.request(event.kind());
        }
    }
}
