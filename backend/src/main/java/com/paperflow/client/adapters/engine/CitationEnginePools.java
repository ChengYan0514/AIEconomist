package com.paperflow.client.adapters.engine;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class CitationEnginePools {
    private CitationEnginePools() {}

    static ExecutorService ioExecutor() {
        var pool = new ThreadPoolExecutor(2, 8, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128),
                runnable -> daemon(runnable, "citation-engine-io"), new ThreadPoolExecutor.CallerRunsPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    static ScheduledExecutorService pollScheduler() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> daemon(runnable, "citation-poll-scheduler"));
    }

    private static Thread daemon(Runnable runnable, String name) {
        var thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }
}
