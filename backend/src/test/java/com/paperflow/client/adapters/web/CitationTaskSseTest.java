package com.paperflow.client.adapters.web;

import com.paperflow.client.citation.CitationEventHub;
import com.paperflow.client.citation.CitationTaskService;
import com.paperflow.client.citation.model.CitationStage;
import com.paperflow.client.citation.model.CitationStyle;
import com.paperflow.client.citation.model.CitationTask;
import com.paperflow.client.citation.model.CitationTaskStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

import static org.mockito.Mockito.*;

class CitationTaskSseTest {
    @Test
    void terminalReplayDoesNotWaitForLiveStreamSenderThreads() {
        var tasks = mock(CitationTaskService.class);
        var sender = mock(ExecutorService.class);
        var id = UUID.randomUUID();
        var state = new CitationTask.State(CitationTaskStatus.FAILED, CitationStage.FAILED, 0, null,
                "INTERRUPTED", "interrupted", Instant.EPOCH, Instant.EPOCH);
        var task = new CitationTask(id, "title", "text", CitationStyle.APA, null, "stub", Instant.EPOCH,
                state, null, null, null);
        when(tasks.detail("user", id)).thenReturn(new CitationTask.Detail(task, List.of()));
        try (var sse = new CitationTaskSse(tasks, new CitationEventHub(), sender, 128)) {
            sse.open("user", id);
            verifyNoInteractions(sender);
        }
    }
}
