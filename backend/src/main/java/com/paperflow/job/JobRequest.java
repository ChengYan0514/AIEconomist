package com.paperflow.job;

import com.paperflow.paper.model.PaperFilter;
import com.paperflow.paper.model.PaperMetadata;
import java.util.List;

public record JobRequest(JobKind kind, List<String> paperIds, String sourceId, Integer yearFrom, Integer yearTo, boolean force) {
    public JobRequest(JobKind kind, List<String> paperIds, String sourceId, Integer yearFrom, Integer yearTo) {
        this(kind, paperIds, sourceId, yearFrom, yearTo, false);
    }

    public JobRequest {
        validateSubmission(kind, force);
        List<String> ids = paperIds == null ? List.of() : paperIds;
        if (ids.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 255)) {
            throw new IllegalArgumentException("包含无效的论文 ID");
        }
        paperIds = ids.stream().distinct().toList();
        sourceId = sourceId == null || sourceId.isBlank() ? null : PaperMetadata.source(sourceId);
        PaperFilter.validateYears(yearFrom, yearTo);
        if (paperIds.isEmpty() == (sourceId == null) || (kind == JobKind.METADATA && sourceId == null)) {
            throw new IllegalArgumentException("请选择论文或一个期刊作为处理范围");
        }
        if (sourceId == null && (yearFrom != null || yearTo != null)) {
            throw new IllegalArgumentException("按期刊处理时可指定年份范围");
        }
    }

    public static void validateSubmission(JobKind kind, boolean force) {
        if (kind == JobKind.PUBLISH) throw new IllegalArgumentException("请提交 PARSE，使用解析即发布");
        if (kind == null || kind == JobKind.ORIGINAL_IMPORT || kind == JobKind.VECTOR_SYNC) throw new IllegalArgumentException("请选择处理阶段");
        if (force && kind != JobKind.VECTORIZE) throw new IllegalArgumentException("仅向量化任务支持强制重算");
    }
}
