package com.paperflow.fulltext;

import com.paperflow.paper.manage.PaperService;
import com.paperflow.paper.model.Paper;
import com.paperflow.paper.model.PaperConflict;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class ParsePublication {
    private final PaperService papers;
    private final FullTextStore text;

    public ParsePublication(PaperService papers, FullTextStore text) {
        this.papers = papers;
        this.text = text;
    }

    public Paper lock(Paper expected) {
        Paper current = papers.lockCurrent(expected.paperId());
        if (current.revision() != expected.revision() || !Objects.equals(current.originalPath(), expected.originalPath())) {
            throw new PaperConflict("ORIGINAL_CHANGED", "原件已更换，请为新原件重新提交处理");
        }
        if (current.archived() != expected.archived() || !Objects.equals(current.latestParseId(), expected.latestParseId())
                || !Objects.equals(current.publishedParseId(), expected.publishedParseId())) {
            throw new PaperConflict("PARSE_CHANGED", "论文或解析产物已变化，请重试");
        }
        return current;
    }

    public void publish(ParseArtifact artifact, List<ContentBlock> blocks, UUID copyFrom, boolean existing) {
        UUID id = artifact.parseId();
        if (!existing) require(text.addArtifact(artifact) == 1);
        if (copyFrom != null) {
            require(text.copyBlocks(copyFrom, id) == blocks.size());
        } else if (blocks != null) {
            for (int start = 0; start < blocks.size(); start += 500) {
                var batch = blocks.subList(start, Math.min(start + 500, blocks.size()));
                require(text.addBlocks(id, batch) == batch.size());
            }
        }
        if (blocks != null) require(text.countStoredBlocks(id) == blocks.size());
        require(text.markPublished(artifact.paperId(), id) == 1);
    }

    static void require(boolean condition) {
        if (!condition) throw new PaperConflict("PARSE_CHANGED", "解析发布的记录或租约已变化，请重试");
    }
}
