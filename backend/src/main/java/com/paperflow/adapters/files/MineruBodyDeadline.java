package com.paperflow.adapters.files;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class MineruBodyDeadline implements AutoCloseable {
    private final ScheduledThreadPoolExecutor timeouts = new ScheduledThreadPoolExecutor(1);

    MineruBodyDeadline() {
        timeouts.setRemoveOnCancelPolicy(true);
    }

    <T> T read(InputStream input, long deadline, Reader<T> reader) throws IOException {
        try (input) {
            var timeout = timeouts.schedule(() -> closeTimedOut(input), deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            try {
                T decoded = reader.read(input);
                MineruHttp.remaining(deadline);
                return decoded;
            } catch (IOException error) {
                if (System.nanoTime() >= deadline && !(error instanceof HttpTimeoutException)) {
                    var expired = new HttpTimeoutException("等待 MinerU 响应体超时");
                    expired.initCause(error);
                    throw expired;
                }
                throw error;
            } finally {
                timeout.cancel(false);
            }
        }
    }

    private static void closeTimedOut(InputStream input) {
        try {
            input.close();
        } catch (IOException ignored) {
            // Normal response handling also closes the body.
        }
    }

    @Override public void close() {
        timeouts.shutdown();
    }

    @FunctionalInterface
    interface Reader<T> {
        T read(InputStream input) throws IOException;
    }
}
