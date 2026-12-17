package com.paperflow.vector;

import com.paperflow.job.JobAudit;
import com.paperflow.job.JobItem;
import com.paperflow.job.JobJson;
import com.paperflow.job.JobKind;
import com.paperflow.job.JobNotifications;
import com.paperflow.job.JobStore;
import com.paperflow.settings.ServiceSettingsService;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class VectorSubmission {
    private final VectorStore store;
    private final JobStore jobs;
    private final JobJson json;
    private final JobAudit audit;
    private final TransactionTemplate transactions;
    private final ServiceSettingsService settings;
    private final String collection;
    private final JobNotifications notifications;

    public VectorSubmission(VectorStore store, JobStore jobs, JobJson json, JobAudit audit,
                            TransactionTemplate transactions, ServiceSettingsService settings, VectorOptions options,
                            JobNotifications notifications) {
        this.store = store;
        this.jobs = jobs;
        this.json = json;
        this.audit = audit;
        this.transactions = transactions;
        this.settings = settings;
        this.collection = options.collection();
        this.notifications = notifications;
    }

    public void requireEnabled(JobKind kind) {
        if ((kind == JobKind.VECTORIZE || kind == JobKind.VECTOR_SYNC) && !settings.current().vector().enabled()) {
            throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭");
        }
    }

    public UUID sync(String actor) {
        requireEnabled(JobKind.VECTOR_SYNC);
        String key = "__SYNC__:" + collection;
        try {
            return transactions.execute(status -> {
                UUID active = store.activeSync(key);
                if (active != null) return active;
                UUID id = UUID.randomUUID();
                String scope = json.write(Map.of("collectionName", collection));
                jobs.create(id, JobKind.VECTOR_SYNC, actor, scope, null);
                jobs.addItems(List.of(new JobItem(id, JobKind.VECTOR_SYNC, 1, collection, key, null, null, scope, "QUEUED", null, null)));
                audit.submitted(actor, "JOB_SUBMIT", jobs.get(id));
                notifications.afterCommit(JobKind.VECTOR_SYNC);
                return id;
            });
        } catch (DuplicateKeyException race) {
            UUID active = store.activeSync(key);
            if (active == null) throw race;
            return active;
        }
    }
}
