package com.paperflow.fulltext;

import com.paperflow.paper.model.Paper;

import java.nio.file.Path;
import java.util.List;

public final class FullTextService {
    private final FullTextStore text;

    public FullTextService(FullTextStore text) {
        this.text = text;
    }

    public List<ContentBlock> blocks(Paper paper, int size, long offset) {
        if (paper.publishedParseId() != null) return text.blocks(paper.publishedParseId(), size, offset);
        return paper.usesLegacyFile() ? text.legacyBlocks(paper.paperId(), size, offset) : List.of();
    }

    public long count(Paper paper) {
        if (paper.publishedParseId() != null) return text.countBlocks(paper.publishedParseId());
        return paper.usesLegacyFile() ? text.countLegacy(paper.paperId()) : 0;
    }

    public Asset asset(Paper paper, int sequence) {
        if (paper.publishedParseId() != null) {
            var block = text.block(paper.publishedParseId(), sequence);
            var parse = text.artifact(paper.publishedParseId());
            if (block != null && block.imagePath() != null) {
                String imagePath = Path.of(parse.storagePath()).resolve(block.imagePath()).toString();
                return new Asset(parse.legacy(), imagePath);
            }
        } else if (paper.usesLegacyFile()) {
            var block = text.legacyBlock(paper.paperId(), sequence);
            if (block != null) return new Asset(true, block.imagePath());
        }
        return new Asset(false, null);
    }

    public record Asset(boolean legacy, String path) {}

}
