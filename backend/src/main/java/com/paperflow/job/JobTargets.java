package com.paperflow.job;

import com.paperflow.paper.manage.PaperJobTarget;
import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.PaperNotFound;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class JobTargets {
    public static final int MAX_TARGETS = 10000;
    private final PaperService papers;
    private final JobJson json;
    private final Supplier<ParseInput> parseInput;

    public JobTargets(PaperService papers, JobJson json, Supplier<ParseInput> parseInput) {
        this.papers = papers;
        this.json = json;
        this.parseInput = parseInput;
    }

    List<JobItem> prepare(UUID id, JobRequest request) {
        if (request.sourceId() != null) papers.validateSource(request.sourceId());
        if (request.kind() == JobKind.METADATA) {
            return List.of(new JobItem(id, request.kind(), 1, request.sourceId(), null, null, null,
                    json.write(request), "QUEUED", null, null));
        }
        var ids = request.paperIds();
        if (ids.size() > MAX_TARGETS) throw tooManyTargets();
        var targets = papers.jobTargets(ids, request.sourceId(), request.yearFrom(), request.yearTo(),
                MAX_TARGETS + 1, request.kind().name());
        if (targets.size() > MAX_TARGETS) throw tooManyTargets();
        if (ids.isEmpty()) ids = targets.stream().map(PaperJobTarget::paperId).toList();
        var byId = targets.stream().collect(Collectors.toMap(PaperJobTarget::paperId, target -> target));
        var result = new ArrayList<JobItem>(ids.size());
        String parseInput = request.kind() == JobKind.PARSE ? json.write(this.parseInput.get()) : "{}";
        for (String paperId : ids) {
            var paper = byId.get(paperId);
            if (paper == null) throw new PaperNotFound();
            result.add(paperItem(id, request.kind(), result.size() + 1, paper, request.force(), parseInput));
        }
        return result;
    }

    private JobConflict tooManyTargets() {
        return new JobConflict("每次最多处理 10000 篇，请缩小范围");
    }

    private JobItem paperItem(UUID id, JobKind kind, int sequence, PaperJobTarget paper, boolean force, String parseInput) {
        String skip = kind == JobKind.VECTORIZE ? null : skipped(kind, paper);
        String input = parseInput;
        if (kind == JobKind.VECTORIZE) input = json.write(Map.of("force", force));
        return new JobItem(id, kind, sequence, paper.title() == null ? paper.paperId() : paper.title(), paper.paperId(),
                paper.revision(), paper.version(), input, skip == null ? "QUEUED" : "SKIPPED", skip, null);
    }

    private String skipped(JobKind kind, PaperJobTarget paper) {
        if (paper.archived()) return "论文已归档";
        if (kind == JobKind.PARSE && !"PDF".equals(paper.originalType())) return "当前原件格式暂不支持解析";
        if (kind == JobKind.MATCH && paper.matchedWorkId() != null) return "已有关联";
        return null;
    }
}
