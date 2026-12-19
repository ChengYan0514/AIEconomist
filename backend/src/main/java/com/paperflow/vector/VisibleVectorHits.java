package com.paperflow.vector;

import com.paperflow.vector.VectorSearchService.Hit;
import com.paperflow.vector.model.VectorRows.SearchPaper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class VisibleVectorHits {
    private VisibleVectorHits() {}

    static List<Hit> select(List<VectorIndex.Candidate> candidates, List<SearchPaper> papers, int limit) {
        var owners = new HashMap<String, List<SearchPaper>>();
        for (SearchPaper paper : papers) {
            addOwner(owners, paper.paperId(), paper);
            if ("LEGACY".equals(paper.source()) && paper.matchedWorkId() != null && !paper.paperId().equals(paper.matchedWorkId())) {
                addOwner(owners, paper.matchedWorkId(), paper);
            }
        }
        var result = new ArrayList<Hit>();
        var seen = new java.util.HashSet<String>();
        for (var candidate : candidates) {
            var matching = owners.getOrDefault(candidate.workId(), List.of()).stream()
                    .filter(paper -> matches(paper, candidate)).limit(2).toList();
            if (matching.size() != 1 || !seen.add(candidate.id())) continue;
            var paper = matching.get(0);
            result.add(new Hit(paper.paperId(), paper.title(), paper.authors(), paper.revision(), paper.publishedParseId(),
                    candidate.section(), candidate.text(), candidate.start(), candidate.end(), candidate.score()));
            if (result.size() == limit) break;
        }
        return List.copyOf(result);
    }

    private static void addOwner(Map<String, List<SearchPaper>> owners, String key, SearchPaper paper) {
        owners.computeIfAbsent(key, ignored -> new ArrayList<>()).add(paper);
    }

    private static boolean matches(SearchPaper paper, VectorIndex.Candidate candidate) {
        String prefix = paper.chunkPrefix();
        if (prefix == null || !candidate.id().startsWith(prefix)) return false;
        String index = candidate.id().substring(prefix.length());
        return index.matches("[0-9]{6}") && Integer.parseInt(index) < paper.chunkCount();
    }
}
