package com.paperflow.job;

import com.paperflow.paper.manage.PaperService;

import java.util.List;
import java.util.UUID;

public final class JobQueries {
    private final JobStore jobs;
    private final PaperService papers;

    public JobQueries(JobStore jobs, PaperService papers) {
        this.jobs = jobs;
        this.papers = papers;
    }

    public JobSummary get(UUID id) {
        return jobs.require(id);
    }

    public List<JobSummary> list(JobKind kind, String state, int size, long offset) {
        return jobs.list(kind, state, size, offset);
    }

    public long count(JobKind kind, String state) {
        return jobs.count(kind, state);
    }

    public List<JobItem> items(UUID id, String state, int size, long offset) {
        return jobs.items(id, state, size, offset);
    }

    public long countItems(UUID id, String state) {
        return jobs.countItems(id, state);
    }

    public PaperHistory paperHistory(String paperId, int size, long offset) {
        papers.get(paperId);
        return new PaperHistory(jobs.paperHistory(paperId, size, offset), jobs.countPaperHistory(paperId));
    }

    public record PaperHistory(List<PaperJobRecord> items, long total) {}
}
