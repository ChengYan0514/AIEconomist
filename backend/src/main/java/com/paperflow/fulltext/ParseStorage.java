package com.paperflow.fulltext;

import com.paperflow.fulltext.ParseArtifact.CacheKey;
import com.paperflow.paper.model.Paper;

import java.io.IOException;
import java.util.List;
import java.util.function.Predicate;

public interface ParseStorage {
    void checkCapacity() throws IOException;
    boolean canStage();
    void verifyOriginal(Paper paper) throws IOException;
    String originalSha256(Paper paper) throws IOException;
    void validateAssets(ParseArtifact artifact, List<ContentBlock> blocks) throws IOException;
    boolean sameBlocks(List<ContentBlock> left, List<ContentBlock> right) throws IOException;
    void verify(ParseArtifact source, List<ContentBlock> blocks) throws IOException;
    Draft stage(Paper paper, CacheKey key) throws IOException;
    void clean(Predicate<String> referenced);

    interface Draft extends AutoCloseable {
        ParseArtifact artifact();
        ParseArtifact seal(List<ContentBlock> blocks) throws IOException;
        ParseArtifact copy(ParseArtifact source, List<ContentBlock> blocks) throws IOException;
        @Override void close() throws IOException;
    }
}
