package com.paperflow.client.citation;

import com.paperflow.client.citation.model.CitationStage;
import com.paperflow.client.citation.model.CitationStyle;
import com.paperflow.client.citation.model.CitationTask;
import com.paperflow.client.citation.model.CitationTaskStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CitationTaskServiceReadOptimizationTest {
    @Test
    void detailAndMatchingStyleExportAvoidRowLocksAndHeavyPayload() {
        var store = mock(CitationTaskStore.class);
        var lifecycle = mock(CitationTaskLifecycle.class);
        var runner = mock(CitationTaskRunner.class);
        var engine = mock(CitationEngine.class);
        var events = new CitationEventHub();
        var service = new CitationTaskService(store, lifecycle, runner, engine, events,
                new CitationFormatter(), new BibtexExporter(), 3);
        UUID id = UUID.randomUUID();
        var now = Instant.now();
        var task = new CitationTask(id, "Trade Paper", "Trade grows.", CitationStyle.APA, null, "stub", now,
                new CitationTask.State(CitationTaskStatus.SUCCEEDED, CitationStage.COMPLETED, 1.0, null, null, null, now, now),
                null, "Trade grows (Smith, 2024).", "Smith, A. (2024). Trade.");
        when(store.readDetail(id, "alice")).thenReturn(new CitationTask.Detail(task, List.of()));
        when(store.readExportSnapshot(id, "alice")).thenReturn(new CitationTaskStore.ExportSnapshot(
                "Trade Paper", CitationTaskStatus.SUCCEEDED, CitationStyle.APA,
                "Trade grows (Smith, 2024).", "Smith, A. (2024). Trade."));

        assertThat(service.detail("alice", id).task().title()).isEqualTo("Trade Paper");
        assertThat(service.export("alice", id, CitationTaskService.ExportFormat.TXT, null))
                .contains("Trade grows (Smith, 2024).", "Smith, A. (2024). Trade.");
        assertThat(service.export("alice", id, CitationTaskService.ExportFormat.MD, CitationStyle.APA))
                .contains("# Trade Paper", "Trade grows (Smith, 2024).");

        verify(store, never()).locked(any(), any(), any());
        verify(store, never()).readTask(any(), any());
    }
}
