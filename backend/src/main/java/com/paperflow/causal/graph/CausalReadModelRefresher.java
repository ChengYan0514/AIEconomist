package com.paperflow.causal.graph;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.graph.CausalGraphModels.*;
import com.paperflow.causal.graph.CausalProjection.*;
import com.paperflow.causal.graph.CausalReadModelStore.SnapshotRow;
import com.paperflow.causal.model.CausalUnavailable;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

public final class CausalReadModelRefresher implements AutoCloseable {
    public static final String KEY_SUMMARY = "SUMMARY";
    public static final String KEY_DEFAULT_GRAPH = "DEFAULT_GRAPH";
    public static final String KEY_FIELDS = "FIELDS";

    private final CausalProjectionSource source;
    private final CausalReadModelStore store;
    private final ObjectMapper json;
    private final Duration cacheTtl;
    private final CausalProjectionAssembler assembler;
    private final CausalRefreshSchedule schedule;
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final Map<String, CacheEntry> memoryCache = new ConcurrentHashMap<>();
    private RefreshResult lastFullRefresh;

    public CausalReadModelRefresher(CausalProjectionSource source, CausalReadModelStore store, ObjectMapper json,
                                   Duration cacheTtl, CausalRefreshSchedule.Timing timing) {
        this.source = source;
        this.store = store;
        this.json = json;
        this.cacheTtl = cacheTtl;
        this.assembler = new CausalProjectionAssembler(json);
        this.schedule = new CausalRefreshSchedule(this, timing);
    }

    public void start(Runnable recoverPublications) {
        schedule.start(recoverPublications);
    }

    public GraphSummary summary() { return loadSnapshot(KEY_SUMMARY, GraphSummary.class); }
    public GraphData defaultGraph() { return loadSnapshot(KEY_DEFAULT_GRAPH, GraphData.class); }
    public FieldAnalysis fields() { return loadSnapshot(KEY_FIELDS, FieldAnalysis.class); }

    public void refreshAsync() { schedule.wake(); }

    public RefreshResult refreshNow() {
        try {
            return refresh(true);
        } finally {
            refreshAsync();
        }
    }

    public void refreshIfChanged() { refresh(false); }

    public ProjectionStatus status() {
        var current = inspect();
        Long applied = current.state().appliedRevision();
        Long revision = current.revision();
        Long lag = applied == null || revision == null ? null : Math.max(0, revision - applied);
        return new ProjectionStatus(revision != null, revision, applied, current.state().targetTopicVersion(),
                current.state().appliedTopicVersion(), lag, current.state().updatedAt(),
                current.pending() || schedule.pending(), refreshLock.isLocked(), schedule.failures());
    }

    Observation inspect() {
        var main = store.state();
        try {
            return new Observation(main, source.revision(), null);
        } catch (RuntimeException unavailable) {
            return new Observation(main, null, unavailable);
        }
    }

    private RefreshResult refresh(boolean force) {
        Instant requestedAt = Instant.now();
        refreshLock.lock();
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                var observation = inspect();
                if (observation.revision() == null) {
                    throw new CausalUnavailable("CAUSAL_DB_UNAVAILABLE", "因果事实库暂不可用", observation.error());
                }
                var base = observation.state();
                if (!observation.pending()) {
                    if (!force) return null;
                    if (lastFullRefresh != null && lastFullRefresh.refreshedAt().equals(base.updatedAt())
                            && lastFullRefresh.refreshedAt().isAfter(requestedAt)) return lastFullRefresh;
                }
                var result = rebuild(base, force || !base.permitsDelta());
                if (result != null) return result;
            }
            throw new CausalUnavailable("CAUSAL_PROJECTION_CHANGED", "投影版本已变化，刷新将在后台重试");
        } finally {
            refreshLock.unlock();
        }
    }

    private RefreshResult rebuild(State base, boolean full) {
        var facts = source.capture(full ? null : base.appliedRevision());
        var main = loadMainInputs(facts);
        if (!main.state().equals(base)) return null;
        var update = assembler.build(facts, main);
        if (update == null && facts.changed() != null) {
            facts = source.capture(null);
            main = loadMainInputs(facts);
            if (!main.state().equals(base)) return null;
            update = assembler.build(facts, main);
        }
        if (update == null) throw new IllegalStateException("Causal projection inputs disagree within the source snapshot");
        Instant completed = store.apply(update);
        if (completed == null) return null;
        memoryCache.clear();
        var result = new RefreshResult(update.revision(), update.indexedEdges(), completed);
        if (update.changed() == null) lastFullRefresh = result;
        return result;
    }

    private MainInputs loadMainInputs(Facts facts) {
        var works = facts.pairs().stream().map(CausalFactReader.PaperClaimPair::workId).collect(Collectors.toSet());
        return store.projectionInputs(works, facts.changed() != null);
    }

    private <T> T loadSnapshot(String key, Class<T> type) {
        var state = store.state();
        var cached = memoryCache.get(key);
        if (cached != null && state.equals(cached.state()) && cached.expiresAt().isAfter(Instant.now())) {
            return type.cast(cached.value());
        }
        SnapshotRow row = store.findSnapshot(key);
        if (row == null) {
            refresh(state.appliedRevision() != null);
            state = store.state();
            row = store.findSnapshot(key);
        }
        if (row == null) throw new CausalUnavailable("CAUSAL_PROJECTION_UNAVAILABLE", "因果投影尚未就绪");
        T parsed = parse(row, type);
        memoryCache.put(key, new CacheEntry(state, parsed, Instant.now().plus(cacheTtl)));
        return parsed;
    }

    private <T> T parse(SnapshotRow row, Class<T> type) {
        try {
            T result = json.readValue(row.payload(), type);
            if (result instanceof GraphSummary summary) {
                return type.cast(new GraphSummary(summary.overview(), summary.subfields(), summary.methods(),
                        new DatasetVersion(row.revision(), "revision-" + row.revision(), row.refreshedAt())));
            }
            return result;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot parse causal snapshot", error);
        }
    }

    @Override public void close() { schedule.close(); }

    record Observation(State state, Long revision, RuntimeException error) {
        boolean pending() { return revision == null || !state.matches(revision); }
    }

    private record CacheEntry(State state, Object value, Instant expiresAt) {}
}
