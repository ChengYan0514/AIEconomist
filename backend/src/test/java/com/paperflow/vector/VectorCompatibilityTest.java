package com.paperflow.vector;

import com.paperflow.settings.ServiceSettings.VectorConfig;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class VectorCompatibilityTest {
    @Test
    void sharesOneProbeAcrossConcurrentExplicitVerifications() throws Exception {
        var index = mock(VectorIndex.class);
        var config = new VectorConfig(true, "http://localhost/v1", "test", 2048, "");
        var service = new VectorCompatibility(index, mock(VectorEmbedding.class));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(index).checkSchema();
        var first = CompletableFuture.runAsync(() -> service.verify(config));
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var second = new CompletableFuture<Void>();
        var waiter = new Thread(() -> {
            try {
                service.verify(config);
                second.complete(null);
            } catch (RuntimeException error) {
                second.completeExceptionally(error);
            }
        });
        waiter.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        try {
            while (waiter.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.sleep(1);
            assertThat(waiter.getState()).isEqualTo(Thread.State.WAITING);
        } finally {
            release.countDown();
        }
        CompletableFuture.allOf(first, second).get(5, TimeUnit.SECONDS);
        verify(index, times(1)).checkSchema();

    }

    @Test
    void aProbeStartedBeforeInvalidationCannotReplaceCurrentCache() throws Exception {
        var index = mock(VectorIndex.class);
        var config = new VectorConfig(true, "http://localhost/v1", "test", 2048, "");
        var service = new VectorCompatibility(index, mock(VectorEmbedding.class));
        var staleEntered = new CountDownLatch(1);
        var staleRelease = new CountDownLatch(1);
        doAnswer(call -> {
            staleEntered.countDown();
            assertThat(staleRelease.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).doNothing().when(index).checkSchema();
        var stale = CompletableFuture.runAsync(() -> service.require(config));
        assertThat(staleEntered.await(5, TimeUnit.SECONDS)).isTrue();
        service.invalidate();
        service.require(config);
        staleRelease.countDown();
        stale.get(5, TimeUnit.SECONDS);
        service.require(config);
        verify(index, times(2)).checkSchema();
    }
}
