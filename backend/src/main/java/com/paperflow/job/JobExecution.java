package com.paperflow.job;

import com.paperflow.paper.model.PaperConflict;
import com.paperflow.paper.model.PaperNotFound;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.NoSuchFileException;

public final class JobExecution {
    private static final Logger log = LoggerFactory.getLogger(JobExecution.class);
    private final JobStore jobs;
    private final TransactionTemplate transactions;
    private final JobAudit audit;

    public JobExecution(JobStore jobs, TransactionTemplate transactions, JobAudit audit) {
        this.jobs = jobs;
        this.transactions = transactions;
        this.audit = audit;
    }

    public void check(JobItem item) {
        if (!jobs.claimActive(item.jobId(), item.sequence())) throw expired();
    }

    public void fence(JobItem item) {
        if (!jobs.fence(item.jobId(), item.sequence())) throw expired();
    }

    public void run(ClaimedJob claimed, Action action) {
        JobItem item = claimed.item();
        String actor = claimed.username();
        try {
            check(item);
            action.run();
        } catch (InterruptedException error) {
            failed(item, actor, "INTERRUPTED", "任务执行中断，可重试");
            Thread.currentThread().interrupt();
        } catch (NoSuchFileException error) {
            failed(item, actor, "FILE_MISSING", "登记的原件或解析产物不可读取");
        } catch (PaperConflict error) {
            failed(item, actor, error.code(), error.getMessage());
        } catch (PaperNotFound error) {
            failed(item, actor, "PAPER_NOT_FOUND", error.getMessage());
        } catch (JobConflict error) {
            failed(item, actor, "CLAIM_EXPIRED", error.getMessage());
        } catch (IllegalArgumentException error) {
            failed(item, actor, "INVALID_INPUT", error.getMessage());
        } catch (IOException error) {
            log.warn("File stage {} failed for job {} item {}", item.kind(), item.jobId(), item.sequence(), error);
            if (item.kind() == JobKind.PARSE) {
                failed(item, actor, "PARSE_FAILED", "MinerU 解析失败，请检查原件和解析服务");
            } else {
                failed(item, actor, "FILE_PROCESSING_FAILED", "文件读取或处理失败");
            }
        } catch (RuntimeException error) {
            log.error("Job {} item {} failed", item.jobId(), item.sequence(), error);
            failed(item, actor, "EXECUTION_FAILED", "执行失败，可查看服务日志或重试");
        }
    }

    public void completed(JobItem item, String actor, Outcome outcome) {
        if (!finish(item, actor, outcome)) throw expired();
    }

    private void failed(JobItem item, String actor, String code, String message) {
        finish(item, actor, new Outcome("FAILED", message, null, code, item.fileRevision()));
    }

    private boolean finish(JobItem item, String actor, Outcome outcome) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (jobs.finish(item.jobId(), item.sequence(), item.paperId(), outcome.state(), outcome.message(), outcome.data()) != 1) {
                return false;
            }
            audit.executed(actor, item, outcome.state(), outcome.code(), outcome.revision());
            return true;
        }));
    }

    public static JobConflict expired() {
        return new JobConflict("任务执行时间已到期");
    }

    @FunctionalInterface
    public interface Action {
        void run() throws IOException, InterruptedException;
    }

    public record Outcome(String state, String message, String data, String code, Long revision) {}
}
