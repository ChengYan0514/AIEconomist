package com.paperflow.adapters.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.paperflow.account.model.AccountAccess;
import com.paperflow.account.model.Permission;
import com.paperflow.causal.graph.CausalOverview;
import com.paperflow.causal.model.CausalOverviewStats;
import com.paperflow.library.PaperQueryService;
import com.paperflow.paper.model.PaperStatus;
import com.paperflow.vector.VectorSearchService;
import com.paperflow.vector.model.VectorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.function.Supplier;

@RestController
public final class OverviewSummaryController {
    private static final Logger LOG = LoggerFactory.getLogger(OverviewSummaryController.class);
    private final PaperQueryService papers;
    private final VectorSearchService vectors;
    private final CausalOverview causal;

    public OverviewSummaryController(PaperQueryService papers, VectorSearchService vectors, CausalOverview causal) {
        this.papers = papers;
        this.vectors = vectors;
        this.causal = causal;
    }

    @GetMapping("/api/overview/summary")
    Summary summary(@RequestAttribute(WorkspaceAccess.CURRENT_ACCOUNT) AccountAccess account) {
        return new Summary(section("papers", papers::statusCounts), section("vector", this::vectorOverview),
                account.permissions().contains(Permission.CAUSAL_READ)
                        ? section("causal", () -> causal.overviewStats(null)) : null);
    }

    @RequestMapping(path = "/api/overview/summary", method = RequestMethod.HEAD)
    ResponseEntity<Void> headers() {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).build();
    }

    private VectorSearchService.Overview vectorOverview() {
        var overview = vectors.overview();
        if (overview.collectionChunkCount() == null) {
            throw new VectorException("VECTOR_INDEX_UNAVAILABLE", "无法读取向量集合统计");
        }
        return overview;
    }

    private <T> Section<T> section(String name, Supplier<T> load) {
        try {
            return new Section<>(true, load.get(), null);
        } catch (RuntimeException error) {
            LOG.warn("Overview section {} unavailable", name, error);
            return new Section<>(false, null, "SECTION_UNAVAILABLE");
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Summary(Section<Map<PaperStatus, Long>> papers, Section<VectorSearchService.Overview> vector,
                   Section<CausalOverviewStats> causal) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Section<T>(boolean available, T data, String error) {}
}
