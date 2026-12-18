package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.adapters.files.FileStorage;
import com.paperflow.adapters.files.ZipOriginalArchive;
import com.paperflow.audit.AuditLog;
import com.paperflow.fulltext.*;
import com.paperflow.job.*;
import com.paperflow.openalex.MatchHandler;
import com.paperflow.openalex.MetadataImportHandler;
import com.paperflow.openalex.OpenAlexService;
import com.paperflow.original.OriginalArchive;
import com.paperflow.original.OriginalImportHandler;
import com.paperflow.original.OriginalImports;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.settings.ServiceSettingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
class JobConfiguration {
    @Bean
    JobExecution jobExecution(JobStore jobs, TransactionTemplate transactions, JobAudit audit) {
        return new JobExecution(jobs, transactions, audit);
    }

    @Bean
    ParseJobs parseJobs(JobStore jobs, JobJson json, PdfParser parser, AtomicParse atomic, JobExecution execution, JobAudit audit) {
        return new ParseJobs(jobs, json, parser, atomic, execution, audit);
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
    JobAudit jobAudit(AuditLog audit) {
        return new JobAudit(audit);
    }

    @Bean
    JobNotifications jobNotifications(ApplicationEventPublisher events) {
        return new JobNotifications(events);
    }

    @Bean
    JobQueries jobQueries(JobStore jobs, PaperService papers) {
        return new JobQueries(jobs, papers);
    }

    @Bean
    JobSubmissions jobSubmissions(JobStore jobs, PaperService papers, JobJson json, TransactionTemplate transactions,
                                  JobAudit audit, JobNotifications notifications, ParseJobs parsing) {
        var targets = new JobTargets(papers, json, parsing::input);
        return new JobSubmissions(jobs, targets, json, transactions, audit, notifications);
    }

    @Bean
    JobRetries jobRetries(JobStore jobs, JobJson json, TransactionTemplate transactions,
                          JobSubmissions submissions, ParseJobs parsing) {
        return new JobRetries(jobs, json, transactions, submissions, parsing::input);
    }

    @Bean
    OriginalImports originalImports(OriginalArchive archive, JobSubmissions jobs, JobJson json, PaperService papers) {
        return new OriginalImports(archive, jobs, json, papers);
    }

    @Bean
    JobWorker jobWorker(JobExecution execution, JobJson json, OriginalArchive archive, PaperService papers,
                        ParseJobs parsing, OpenAlexService openAlex) {
        return new JobWorker(Map.of(
                JobKind.ORIGINAL_IMPORT, new OriginalImportHandler(archive, papers, json, execution),
                JobKind.PARSE, parsing,
                JobKind.METADATA, new MetadataImportHandler(openAlex, json, execution),
                JobKind.MATCH, new MatchHandler(openAlex, json, execution)));
    }

    @Bean
    JobRunner jobRunner(JobStore jobs, JobWorker worker, JobAudit audit, TransactionTemplate transactions,
                        MineruProperties mineru, ParseStorage storage, ServiceSettingsService settings) {
        return new JobRunner(jobs, worker, audit, transactions, () -> settings.current().mineru().timeout(),
                storage::canStage, mineru.mineruInFlight());
    }

    @Bean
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
