package com.paperflow.causal.extraction;

import com.paperflow.causal.extraction.CausalBatchStore.RunRow;
import com.paperflow.causal.extraction.CausalExtractionModels.BlockExportRow;
import com.paperflow.causal.model.CausalConflict;

import java.util.List;

record CausalPublicationInput(List<BlockExportRow> blocks, String hash) {
    static CausalPublicationInput load(CausalBatchStore store, CausalPayloadValidator validator, RunRow run) {
        if (!store.isPaperEligible(run.paperId(), run.workId(), run.sourceId())) throw changed();
        var input = store.loadPublishedBlocks(run.paperId());
        if (input.blocks().isEmpty()) {
            throw new CausalConflict("NO_PUBLISHED_BLOCKS", "NO_PUBLISHED_BLOCKS: 缺少可用的已发布全文内容块");
        }
        String content = validator.inputHash(run.paperId(), run.workId(), run.sourceId(), input.blocks());
        String current = CausalPayloadValidator.digest("SHA-256", input.parseId() + ":" + content);
        if (run.inputHash() == null || current.equals(run.inputHash())) {
            return new CausalPublicationInput(input.blocks(), current);
        }
        // Historical runs used the content hash without the published parse ID.
        if (content.equals(run.inputHash()) && !store.publishedAfterBatchStarted(run.runId())) {
            return new CausalPublicationInput(input.blocks(), content);
        }
        throw changed();
    }

    void verify(String expected) {
        if (!hash.equals(expected)) throw changed();
    }

    static CausalConflict changed() {
        return new CausalConflict("INPUT_CHANGED", "INPUT_CHANGED: 发布前检测到全文或关联已变化");
    }
}
