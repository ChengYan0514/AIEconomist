package com.paperflow.vector;

import com.paperflow.job.JobItem;
import com.paperflow.job.JobItemKey;
import com.paperflow.job.JobJson;
import com.paperflow.paper.model.PaperMetadata;
import com.paperflow.settings.ServiceSettings.VectorConfig;
import com.paperflow.vector.model.VectorException;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.Set;

final class VectorWork {
    final JobItem item;
    final PaperSnapshot paper;
    VectorChunkBuffer chunks;
    String contentHash;
    int chunkCount;
    String prefix;
    volatile VectorException error;
    volatile boolean wrote;
    volatile boolean ambiguousWrite;
    boolean skipped;

    VectorWork(JobItem item, PaperSnapshot paper) {
        this.item = item;
        this.paper = paper;
    }

    static VectorWork qualify(JobItem item, PaperSnapshot paper, Set<JobItemKey> reserved, VectorConfig config,
                              String collection, JobJson json) {
        var work = new VectorWork(item, paper);
        try {
            if (!config.enabled()) throw new VectorException("VECTOR_DISABLED", "全文向量化已关闭");
            if (paper == null || !paper.eligible()) throw new VectorException("PREREQUISITE_MISSING", "请先发布全文并确保论文未归档");
            if (bytes(paper.paperId()) > 64) throw new VectorException("PAPER_ID_TOO_LONG", "论文 ID 超过 64 UTF-8 字节");
            if (!reserved.contains(new JobItemKey(item.jobId(), item.sequence()))) {
                throw new VectorException("CLAIM_EXPIRED", "向量任务执行时间已到期");
            }
            work.skipped = !work.forced(json) && paper.sameSnapshot(collection) && "LEGACY".equals(paper.vectorSource());
        } catch (VectorException error) {
            work.error = error;
        }
        return work;
    }

    void validateChunks(VectorConfig config, String collection, JobJson json) {
        if (chunkCount == 0) throw new VectorException("EMPTY_FULL_TEXT", "已发布全文没有可向量化的切片");
        if (bytes(paper.sourceId()) > 128 || bytes(PaperMetadata.doi(paper.doi())) > 512) {
            throw new VectorException("VECTOR_FIELD_TOO_LONG", "论文元数据或切片数超过集合字段上限");
        }
        skipped = !forced(json) && paper.sameSnapshot(collection) && config.model().equals(paper.modelName())
                && contentHash.equals(paper.contentHash());
        prefix = json.tree(item.result()).path("pendingPrefix").asText();
        if (prefix.equals(paper.chunkPrefix()) || (paper.cleanupTargets() != null
                && json.tree(paper.cleanupTargets()).has(collection + ":" + prefix))) {
            throw new VectorException("VECTOR_PREFIX_CONFLICT", "切片前缀已被使用，请重试");
        }
    }

    private boolean forced(JobJson json) {
        return json.tree(item.input()).path("force").asBoolean();
    }

    private static int bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }
}
