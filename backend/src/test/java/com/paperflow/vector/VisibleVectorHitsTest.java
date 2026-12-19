package com.paperflow.vector;

import com.paperflow.vector.VectorIndex.Candidate;
import com.paperflow.vector.model.VectorRows.SearchPaper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class VisibleVectorHitsTest {
    @Test
    void filtersStaleAmbiguousAndRepeatedChunksBeforeApplyingLimit() {
        var papers = List.of(legacy("p1", "W1"), legacy("p2", "W2"), legacy("p3", "W2"));
        var candidates = List.of(hit("W2", "000000"), hit("W1", "000002"), hit("W1", "00001"),
                hit("W1", "000001"), hit("W1", "000001"), hit("W1", "000000"));

        var hits = VisibleVectorHits.select(candidates, papers, 2);

        assertThat(hits).extracting(VectorSearchService.Hit::paperId).containsExactly("p1", "p1");
        assertThat(hits).extracting(VectorSearchService.Hit::text).containsExactly("000001", "000000");
        assertThat(VisibleVectorHits.select(candidates, papers, 1)).containsExactly(hits.get(0));
    }

    private SearchPaper legacy(String paperId, String workId) {
        return new SearchPaper(paperId, workId, "title", "", 1, null, "LEGACY", workId + ":v3:", 2);
    }

    private Candidate hit(String workId, String suffix) {
        return new Candidate(workId + ":v3:" + suffix, workId, "", suffix, 1, 2, 0.9);
    }
}
