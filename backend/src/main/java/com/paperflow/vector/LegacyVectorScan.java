package com.paperflow.vector;

import com.paperflow.vector.VectorIndex.LegacyChunk;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

final class LegacyVectorScan implements AutoCloseable {
    private static final int QUERY_LIMIT = 16384;
    private static final String VERSION = ":v3:";
    private final VectorIndex index;
    private final int batch;
    private final ExecutorService scans;

    LegacyVectorScan(VectorIndex index, VectorOptions options) {
        this.index = index;
        batch = options.syncBatchSize();
        scans = Executors.newFixedThreadPool(options.syncConcurrency());
    }

    boolean hasWorkIndex() {
        return index.hasWorkIndex();
    }

    Map<String, List<LegacyChunk>> read(List<String> keys, boolean indexed) {
        var pending = new ArrayList<CompletableFuture<List<LegacyChunk>>>();
        for (int start = 0; start < keys.size(); start += batch) {
            var group = keys.subList(start, Math.min(start + batch, keys.size()));
            pending.add(CompletableFuture.supplyAsync(() -> indexed ? byWork(group) : byPrimaryKey(group), scans));
        }
        return pending.stream().flatMap(result -> result.join().stream()).filter(LegacyVectorMatch::legacyId)
                .collect(Collectors.groupingBy(LegacyChunk::workId));
    }

    private List<LegacyChunk> byWork(List<String> keys) {
        var rows = index.byWork(keys, QUERY_LIMIT);
        if (rows.size() < QUERY_LIMIT) return rows;
        if (keys.size() == 1) return prefixes(List.of(keys.get(0) + VERSION));
        int middle = keys.size() / 2;
        var split = new ArrayList<>(byWork(keys.subList(0, middle)));
        split.addAll(byWork(keys.subList(middle, keys.size())));
        return split;
    }

    private List<LegacyChunk> byPrimaryKey(List<String> keys) {
        var first = index.byId(keys.stream().map(key -> key + VERSION + "000000").toList());
        var found = first.stream().filter(LegacyVectorMatch::legacyId).map(row -> row.workId() + VERSION).distinct().toList();
        return found.isEmpty() ? List.of() : prefixes(found);
    }

    private List<LegacyChunk> prefixes(List<String> prefixes) {
        var rows = index.byPrefix(prefixes, QUERY_LIMIT, null);
        if (rows.size() < QUERY_LIMIT) return rows;
        var split = new ArrayList<LegacyChunk>();
        if (prefixes.size() > 1) {
            int middle = prefixes.size() / 2;
            split.addAll(prefixes(prefixes.subList(0, middle)));
            split.addAll(prefixes(prefixes.subList(middle, prefixes.size())));
        } else {
            String prefix = prefixes.get(0);
            if (prefix.length() - prefix.lastIndexOf(':') > 6) {
                throw new VectorException("LEGACY_SCAN_LIMIT", "历史切片扫描达到集合返回上限");
            }
            for (int digit = 0; digit < 10; digit++) split.addAll(prefixes(List.of(prefix + digit)));
        }
        return split;
    }

    @Override public void close() { scans.shutdownNow(); }
}
