package com.paperflow.adapters.web;

import com.paperflow.vector.VectorSearchService;
import com.paperflow.vector.VectorRemoval;
import com.paperflow.vector.VectorSubmission;
import com.paperflow.vector.model.VectorRows.Detail;
import com.paperflow.vector.model.VectorStatus;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class VectorController {
    record DetailView(VectorStatus vectorStatus, String source, int vectorChunkCount, String collectionName,
                      String modelName, int dimension, OffsetDateTime vectorizedAt, String lastError, boolean cleanupPending) {
        static DetailView from(Detail row) {
            return new DetailView(row.vectorStatus(), row.source(), row.vectorChunkCount(), row.collectionName(),
                    row.modelName(), row.dimension(), row.vectorizedAt(), row.lastError(), row.cleanupPending());
        }
    }

    record SyncJob(UUID jobId) {}

    private final VectorSearchService vectors;
    private final VectorSubmission submission;
    private final VectorRemoval removal;
    private final AuditAttempt audit;

    public VectorController(VectorSearchService vectors, VectorSubmission submission, VectorRemoval removal, AuditAttempt audit) {
        this.vectors = vectors;
        this.removal = removal;
        this.submission = submission;
        this.audit = audit;
    }

    @GetMapping("/papers/{paperId}/vector")
    DetailView detail(@PathVariable String paperId) {
        return DetailView.from(vectors.detail(paperId));
    }

    @DeleteMapping("/papers/{paperId}/vector")
    @ResponseStatus(HttpStatus.ACCEPTED)
    DetailView remove(@PathVariable String paperId, Principal actor) {
        return DetailView.from(audit.run(actor.getName(), "PAPER_VECTOR_REMOVE", "PAPER", paperId,
                () -> removal.remove(paperId, actor.getName())));
    }

    @GetMapping("/vector/overview")
    VectorSearchService.Overview overview() { return vectors.overview(); }

    @PostMapping("/vector/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    SyncJob sync(Principal actor) {
        return new SyncJob(audit.run(actor.getName(), "JOB_SUBMIT", "JOB_COLLECTION", "jobs",
                () -> submission.sync(actor.getName())));
    }

    @PostMapping("/vector/search")
    VectorSearchService.Results search(@RequestBody VectorSearchService.Search request) {
        return vectors.search(request);
    }
}
