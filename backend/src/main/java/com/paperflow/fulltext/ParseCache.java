package com.paperflow.fulltext;

import com.paperflow.fulltext.ParseArtifact.CacheKey;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class ParseCache implements AutoCloseable {
    private final FullTextStore text;
    private final java.util.concurrent.ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();

    public ParseCache(FullTextStore text) {
        this.text = text;
    }

    public Lease tryAcquire(CacheKey key) {
        UUID owner = UUID.randomUUID();
        return text.takeCache(key, owner) ? new Lease(key, owner) : null;
    }

    @Override public void close() {
        heartbeat.shutdownNow();
    }

    public final class Lease implements AutoCloseable {
        private final CacheKey key;
        private final UUID owner;
        private final ScheduledFuture<?> renewal;

        Lease(CacheKey key, UUID owner) {
            this.key = key;
            this.owner = owner;
            renewal = heartbeat.scheduleWithFixedDelay(this::renew, 20, 20, TimeUnit.SECONDS);
        }

        public void fence() {
            ParsePublication.require(text.lockCache(key, owner));
        }

        public void complete(UUID id) {
            ParsePublication.require(text.completeCache(key, owner, id) == 1);
        }

        private void renew() {
            try {
                text.renewCache(key, owner);
            } catch (RuntimeException error) {
                LoggerFactory.getLogger(ParseCache.class).warn("Could not renew parse cache lease", error);
            }
        }

        @Override public void close() {
            renewal.cancel(false);
            try {
                text.releaseCache(key, owner);
            } catch (RuntimeException error) {
                LoggerFactory.getLogger(ParseCache.class).warn("Could not release parse cache lease; it will expire", error);
            }
        }
    }
}
