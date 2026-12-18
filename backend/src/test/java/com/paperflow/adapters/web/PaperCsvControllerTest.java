package com.paperflow.adapters.web;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.library.PaperQueryService;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.VectorSearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaperCsvControllerTest {
    private final PaperQueryService papers = mock(PaperQueryService.class);
    private final AuditLog audit = mock(AuditLog.class);
    private final PaperCsvController controller = new PaperCsvController(papers, audit, mock(VectorSearchService.class), 1);

    @Test
    void saturatedExportReturns429AndCapacityReturnsWhenTheActiveExportFinishes() throws Exception {
        var active = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        when(papers.export(any(), any())).thenAnswer(invocation -> {
            active.countDown();
            assertThat(finish.await(5, TimeUnit.SECONDS)).isTrue();
            return 0L;
        });
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var first = mvc.perform(get("/api/papers/export").principal(() -> "reader"))
                .andExpect(request().asyncStarted()).andReturn();
        try {
            assertThat(active.await(5, TimeUnit.SECONDS)).isTrue();
            var second = mvc.perform(get("/api/papers/export").principal(() -> "reader"))
                    .andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(second)).andExpect(status().isTooManyRequests())
                    .andExpect(header().doesNotExist("Content-Disposition"))
                    .andExpect(jsonPath("$.code").value("EXPORT_BUSY"));
        } finally {
            finish.countDown();
        }
        mvc.perform(asyncDispatch(first)).andExpect(status().isOk());
        var retry = mvc.perform(get("/api/papers/export").principal(() -> "reader")).andReturn();
        mvc.perform(asyncDispatch(retry)).andExpect(status().isOk());
        verify(audit).record("reader", "PAPER_CSV_EXPORT", "PAPER_COLLECTION", "papers",
                AuditOutcome.FAILED, Map.of("code", "EXPORT_BUSY"));
    }

    @Test
    void disconnectDuringOutputAuditsFailureAndReleasesThePermit() throws Exception {
        when(papers.export(any(), any())).thenAnswer(invocation -> {
            Consumer<PaperCsvRow> output = invocation.getArgument(1);
            output.accept(new PaperCsvRow("paper", "S123", 2024, "长".repeat(9000), "Alice", null, PaperStatus.PUBLISHED));
            return 1L;
        });
        var filters = new PaperFilters(null, null, null, null, null, null, null, null);
        var stream = controller.export(filters, new org.springframework.validation.BeanPropertyBindingResult(filters, "filters"),
                () -> "reader").getBody();
        assertThatThrownBy(() -> stream.writeTo(new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("client disconnected"); }
        })).isInstanceOf(IOException.class).hasMessage("client disconnected");
        verify(audit).record("reader", "PAPER_CSV_EXPORT", "PAPER_COLLECTION", "papers",
                AuditOutcome.FAILED, Map.of("code", "EXPORT_FAILED"));
        var output = new ByteArrayOutputStream();
        stream.writeTo(output);
        assertThat(output.toString(java.nio.charset.StandardCharsets.UTF_8)).contains("paper,S123,2024,");
        verify(audit).record(eq("reader"), eq("PAPER_CSV_EXPORT"), eq("PAPER_COLLECTION"), eq("papers"),
                eq(AuditOutcome.SUCCEEDED), argThat(summary -> summary.get("exportedRows").equals(1L)));
    }
}
