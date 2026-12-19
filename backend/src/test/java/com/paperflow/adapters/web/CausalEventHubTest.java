package com.paperflow.adapters.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.causal.extraction.CausalBatchStore;
import com.paperflow.causal.extraction.CausalExtractionModels.RunEvent;
import com.paperflow.causal.extraction.CausalExtractionModels.RunMetrics;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CausalEventHubTest {
    private final RunEvent event = new RunEvent(UUID.randomUUID(), UUID.randomUUID(), "p1", "w1",
            "RUNNING", "STAGE1", RunMetrics.empty(), null, Instant.EPOCH);

    @Test
    void keepsTheFlatSsePayloadIncludingBatchStatus() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var data = mapper.valueToTree(new CausalEventHub.Message(event, "RUNNING"));
        assertThat(data.size()).isEqualTo(10);
        assertThat(data.path("batchId").asText()).isEqualTo(event.batchId().toString());
        assertThat(data.path("stage").asText()).isEqualTo("STAGE1");
        assertThat(data.path("batchStatus").asText()).isEqualTo("RUNNING");
    }

    @Test
    void skipsUnobservedBatchesAndRemovesClosedEmitters() {
        var store = mock(CausalBatchStore.class);
        var hub = new CausalEventHub(store);
        hub.publish(event);
        verifyNoInteractions(store);
        var closed = hub.subscribe(event.batchId());
        closed.complete();
        hub.publish(event);
        hub.publish(event);
        verify(store, times(1)).findBatchView(event.batchId());
    }
}
