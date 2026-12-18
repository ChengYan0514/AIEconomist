package com.paperflow.causal.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.graph.CausalFactReader.OverviewStats;
import com.paperflow.causal.graph.CausalProjection.*;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CausalRefreshScheduleTest {
    private final Instant start = Instant.parse("2026-12-18T00:00:00Z");
    private final CausalRefreshSchedule.RefreshWindow window = new CausalRefreshSchedule.RefreshWindow(
            new CausalRefreshSchedule.Timing(Duration.ofSeconds(10), Duration.ofSeconds(60)));

    @Test
    void duplicateRequestsDoNotDelayTheIdleDeadline() {
        assertThat(window.observe(start, start, 1, 1)).isEqualTo(start.plusSeconds(10));
        assertThat(window.observe(start.plusSeconds(9), start, 1, 1)).isEqualTo(start.plusSeconds(10));
        assertThat(window.observe(start.plusSeconds(9), start, 1, 2)).isEqualTo(start.plusSeconds(19));
    }

    @Test
    void continuousPublicationsCannotPushRefreshBeyondTheMaximumWait() {
        window.observe(start, start, 1, 1);
        for (int i = 1; i < 60; i++) window.observe(start.plusSeconds(i), start, i + 1, 1);
        assertThat(window.observe(start.plusSeconds(59), start, 61, 1)).isEqualTo(start.plusSeconds(60));
        window.clear();
        assertThat(window.observe(start.plusSeconds(75), start.plusSeconds(60), 62, 1)).isEqualTo(start.plusSeconds(85));
    }
    @Test
    void retriesFailuresAndRechecksChangesThatArriveDuringTheRebuild() throws Exception {
        var source = mock(CausalProjectionSource.class);
        var store = mock(CausalReadModelStore.class);
        var state = new AtomicReference<>(new State(null, null, 0, null));
        var revision = new AtomicLong(1);
        var calls = new AtomicInteger();
        var applied = new CountDownLatch(2);
        when(store.state()).thenAnswer(call -> state.get());
        when(store.projectionInputs(any(), anyBoolean()))
                .thenAnswer(call -> new MainInputs(state.get(), Map.of(), List.of(), Map.of()));
        when(source.revision()).thenAnswer(call -> revision.get());
        when(source.capture(any())).thenAnswer(call -> {
            int count = calls.incrementAndGet();
            if (count == 1) throw new IllegalStateException("temporary source failure");
            long captured = revision.get();
            if (count == 2) revision.incrementAndGet();
            return new Facts(captured, null, List.of(), List.of(), new OverviewStats(0, 0, 0, 0, 0, 0),
                    List.of(), List.of(), List.of(), List.of());
        });
        when(store.apply(any())).thenAnswer(call -> {
            Update update = call.getArgument(0);
            var now = Instant.now();
            state.set(new State(update.revision(), 0L, 0, now));
            applied.countDown();
            return now;
        });
        try (var refresher = new CausalReadModelRefresher(source, store, new ObjectMapper(), Duration.ofSeconds(1),
                new CausalRefreshSchedule.Timing(Duration.ofMillis(5), Duration.ofMillis(20)))) {
            refresher.start(() -> {});
            assertThat(applied.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(state.get().appliedRevision()).isEqualTo(2);
            assertThat(calls.get()).isEqualTo(3);
        }
    }

}
