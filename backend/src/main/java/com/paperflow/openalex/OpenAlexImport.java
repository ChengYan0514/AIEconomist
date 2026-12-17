package com.paperflow.openalex;

import com.paperflow.paper.model.PaperMetadata;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

final class OpenAlexImport {
    private static final int BATCH_SIZE = 500;
    private static final Duration READ_LIMIT = Duration.ofMinutes(15);
    private final OpenAlexStore catalog;
    private final String schema;
    private final TransactionTemplate read;
    private final TransactionTemplate write;
    private final Semaphore reader = new Semaphore(1);

    OpenAlexImport(OpenAlexStore catalog, String schema, TransactionTemplate transactions) {
        this.catalog = catalog;
        this.schema = schema;
        read = new TransactionTemplate(transactions.getTransactionManager());
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setTimeout((int) READ_LIMIT.toSeconds());
        write = new TransactionTemplate(transactions.getTransactionManager());
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        write.setTimeout(30);
    }

    long scan(String source, Integer from, Integer to, Runnable checkClaim, Runnable fence) {
        if (!reader.tryAcquire()) throw new IllegalStateException("OpenAlex 快照读取已达到并发上限");
        try {
            return read.execute(status -> scanInTransaction(source, from, to, checkClaim, fence));
        } finally {
            reader.release();
        }
    }

    private long scanInTransaction(String source, Integer from, Integer to, Runnable checkClaim, Runnable fence) {
        long started = System.nanoTime();
        catalog.boundSnapshotRead((int) READ_LIMIT.toMillis());
        var rows = new ArrayList<Work>(BATCH_SIZE);
        long[] imported = {0};
        catalog.readSnapshot(schema, source, from, to, work -> {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() - started >= READ_LIMIT.toNanos()) {
                throw new IllegalStateException("OpenAlex 快照读取超时或中断，可重新扫描");
            }
            rows.add(work);
            if (rows.size() == BATCH_SIZE) {
                imported[0] += save(source, rows, checkClaim, fence);
                rows.clear();
            }
        });
        if (!rows.isEmpty()) imported[0] += save(source, rows, checkClaim, fence);
        return imported[0];
    }

    private int save(String source, List<Work> snapshot, Runnable checkClaim, Runnable fence) {
        var byId = new TreeMap<String, Work>();
        for (var work : snapshot) {
            if (work == null || work.workId() == null || work.workId().isBlank()) throw invalidBatch();
            var normalized = new Work(work.workId(), work.year(), work.title(), PaperMetadata.doi(work.doi()), work.authors());
            put(byId, work.workId(), normalized);
        }
        var ids = List.copyOf(byId.keySet());
        var authors = children(catalog.snapshotWorkAuthors(schema, ids), byId, WorkAuthor::workId, WorkAuthor::authorId);
        var topics = children(catalog.snapshotWorkTopics(schema, ids), byId, WorkTopic::workId, WorkTopic::topicId);
        write.executeWithoutResult(status -> {
            catalog.lockSource(source);
            checkClaim.run();
            if (catalog.saveWorks(List.copyOf(byId.values())) != ids.size()) throw invalidBatch();
            catalog.saveWorkSources(source, ids);
            if (!authors.isEmpty() && catalog.saveAuthors(authors) != authors.size()) throw invalidBatch();
            if (!topics.isEmpty() && catalog.saveTopics(topics) > 0 && catalog.advanceTopicRevision() != 1) {
                throw invalidBatch();
            }
            fence.run();
        });
        return ids.size();
    }

    private static <T> List<T> children(List<T> rows, TreeMap<String, Work> works,
                                        Function<T, String> parent, Function<T, String> id) {
        var byWork = new TreeMap<String, TreeMap<String, T>>();
        for (var row : rows) {
            if (row == null) throw invalidBatch();
            String work = parent.apply(row);
            String key = id.apply(row);
            if (work == null || !works.containsKey(work) || key == null || key.isBlank()) throw invalidBatch();
            put(byWork.computeIfAbsent(work, ignored -> new TreeMap<>()), key, row);
        }
        return byWork.values().stream().flatMap(items -> items.values().stream()).toList();
    }

    private static <T> void put(TreeMap<String, T> values, String key, T row) {
        T previous = values.putIfAbsent(key, row);
        if (previous != null && !previous.equals(row)) throw invalidBatch();
    }

    private static IllegalArgumentException invalidBatch() {
        return new IllegalArgumentException("OpenAlex 批次的作品、作者或主题数据不一致");
    }
}
