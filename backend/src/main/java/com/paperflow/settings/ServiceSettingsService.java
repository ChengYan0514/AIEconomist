package com.paperflow.settings;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.settings.SettingsUpdate.VectorUpdate;
import org.springframework.transaction.support.TransactionTemplate;

public final class ServiceSettingsService {
    private final ServiceSettingsStore store;
    private final StoredSettingsCodec codec;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private volatile SettingsSnapshot cached;

    public ServiceSettingsService(ServiceSettingsStore store, StoredSettingsCodec codec, AuditLog audit,
                                  TransactionTemplate transactions) {
        this.store = store;
        this.codec = codec;
        this.audit = audit;
        this.transactions = transactions;
    }

    public ServiceSettings current() {
        return snapshot().current();
    }

    public SettingsSnapshot snapshot() {
        SettingsSnapshot snapshot = cached;
        if (snapshot != null) return snapshot;
        synchronized (this) {
            if (cached == null) cached = codec.decode(store.load());
            return cached;
        }
    }

    public synchronized ServiceSettings update(String actor, SettingsUpdate cmd) {
        if (cmd == null) throw new IllegalArgumentException("配置内容不能为空");
        ServiceSettings next = cmd.apply(current());
        String payload = codec.encode(next);
        transactions.executeWithoutResult(status -> {
            store.save(payload, actor);
            audit.record(actor, "SERVICE_SETTINGS_UPDATE", "SERVICE_SETTINGS", "service_config",
                    AuditOutcome.SUCCEEDED, next.auditSummary());
        });
        cached = codec.decode(store.load());
        return cached.current();
    }

    public String resolveChatApiKey(String candidate, boolean clearApiKey) {
        return SettingsUpdate.resolveKey(candidate, clearApiKey, current().chat().apiKey());
    }

    public String resolveEmbeddingApiKey(String candidate, boolean clearApiKey) {
        return SettingsUpdate.resolveKey(candidate, clearApiKey, current().embedding().apiKey());
    }

    public VectorConfig vectorForProbe(VectorUpdate update) {
        var vector = current().vector();
        return update == null ? vector : update.apply(vector);
    }
}
