package com.paperflow.adapters.web;

import com.paperflow.audit.AuditLog;
import com.paperflow.audit.model.AuditOutcome;
import com.paperflow.causal.model.CausalUnavailable;
import com.paperflow.library.PaperQueryService;
import com.paperflow.paper.model.PaperCsvRow;
import com.paperflow.vector.VectorSearchService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import com.paperflow.library.PaperFilter;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

@RestController
public class PaperCsvController {
    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder()
            .setHeader("paper_id", "source_id", "year", "paper_title", "authors", "doi", "status").build();
    private final PaperQueryService papers;
    private final AuditLog audit;

    private final VectorSearchService vectors;
    private final Semaphore exports;

    public PaperCsvController(PaperQueryService papers, AuditLog audit, VectorSearchService vectors,
                              @Value("${paperflow.csv-export-concurrency}") int concurrency) {
        if (concurrency < 1) throw new IllegalArgumentException("CSV 导出并发上限必须大于零");
        this.vectors = vectors;
        this.exports = new Semaphore(concurrency);
        this.papers = papers;
        this.audit = audit;
    }

    @GetMapping("/api/papers/export")
    ResponseEntity<StreamingResponseBody> export(@ModelAttribute PaperFilters criteria,
                                                  BindingResult errors, Principal principal) throws BindException {
        String actor = principal.getName();
        PaperFilter filter;
        try {
            if (errors.hasErrors()) throw new BindException(errors);
            filter = criteria.toFilter(vectors.collection());
        } catch (BindException | IllegalArgumentException error) {
            recordFailure(actor, "INVALID_INPUT", error);
            throw error;
        }
        return csvResponse().body(output -> exportWithPermit(output, filter, actor));
    }

    @RequestMapping(path = "/api/papers/export", method = RequestMethod.HEAD)
    ResponseEntity<Void> exportHeaders(@ModelAttribute PaperFilters criteria) {
        criteria.toFilter(vectors.collection());
        return csvResponse().build();
    }

    private ResponseEntity.BodyBuilder csvResponse() {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=paperflow-papers.csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
    }

    private void exportWithPermit(OutputStream output, PaperFilter filter, String actor) throws IOException {
        if (!exports.tryAcquire()) {
            var busy = new ExportBusy();
            recordFailure(actor, "EXPORT_BUSY", busy);
            throw busy;
        }
        try {
            stream(output, filter, actor);
        } finally {
            exports.release();
        }
    }

    @ExceptionHandler(ExportBusy.class)
    ResponseEntity<ApiErrors.Error> busy(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, null);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiErrors.Error("EXPORT_BUSY", "CSV 导出正在处理，请稍后重试"));
    }

    @ExceptionHandler(CausalUnavailable.class)
    ResponseEntity<ApiErrors.Error> causalUnavailable(CausalUnavailable error,
                                                      HttpServletResponse response) {
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, null);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiErrors.Error(error.code(), error.getMessage()));
    }

    private static final class ExportBusy extends RuntimeException {}

    private void stream(OutputStream output, PaperFilter filter, String actor) throws IOException {
        long rows;
        try {
            var writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
            writer.write('\uFEFF');
            var csv = new CSVPrinter(writer, FORMAT);
            rows = papers.export(filter, paper -> writeRow(csv, paper));
            csv.flush();
        } catch (UncheckedIOException error) {
            IOException failure = error.getCause();
            recordFailure(actor, "EXPORT_FAILED", failure);
            throw failure;
        } catch (IOException | RuntimeException error) {
            recordFailure(actor, "EXPORT_FAILED", error);
            throw error;
        }
        record(actor, AuditOutcome.SUCCEEDED, summary(filter, rows));
    }

    private void record(String actor, AuditOutcome outcome, Map<String, Object> summary) {
        audit.record(actor, "PAPER_CSV_EXPORT", "PAPER_COLLECTION", "papers", outcome, summary);
    }

    private void recordFailure(String actor, String code, Exception error) {
        AuditAttempt.preserveFailure(error, () -> record(actor, AuditOutcome.FAILED, Map.of("code", code)));
    }

    private Map<String, Object> summary(PaperFilter filter, long rows) {
        var result = new LinkedHashMap<String, Object>();
        result.put("exportedRows", rows);
        result.put("searchApplied", filter.q() != null);
        result.put("archived", filter.archived() == null ? "all" : filter.archived());
        if (filter.sourceId() != null) result.put("sourceId", filter.sourceId());
        if (filter.yearFrom() != null) result.put("yearFrom", filter.yearFrom());
        if (filter.yearTo() != null) result.put("yearTo", filter.yearTo());
        if (filter.status() != null) result.put("status", filter.status().name());
        if (filter.causalStatus() != null) result.put("causalStatus", filter.causalStatus().name());
        if (filter.vectorStatus() != null) result.put("vectorStatus", filter.vectorStatus().name());
        return result;
    }

    private void writeRow(CSVPrinter csv, PaperCsvRow paper) {
        try {
            csv.printRecord(spreadsheet(paper.paperId()), spreadsheet(paper.sourceId()), paper.year(),
                    spreadsheet(paper.title()), spreadsheet(paper.authors()), spreadsheet(paper.doi()), paper.status().name());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private String spreadsheet(String value) {
        if (value == null || value.isEmpty()) return value;
        String significant = value.stripLeading();
        boolean formula = !significant.isEmpty() && "=+-@".indexOf(significant.charAt(0)) >= 0;
        return formula || "\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }
}
