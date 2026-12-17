package com.paperflow.openalex;

import com.paperflow.openalex.OpenAlexStore.Authors;
import com.paperflow.openalex.OpenAlexStore.Candidate;
import com.paperflow.openalex.OpenAlexStore.DoiKey;
import com.paperflow.openalex.OpenAlexStore.SourceYear;
import com.paperflow.paper.model.PaperMetadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class OpenAlexCandidates {
    private final OpenAlexStore catalog;

    OpenAlexCandidates(OpenAlexStore catalog) {
        this.catalog = catalog;
    }

    Map<String, Selection> find(List<MatchPaper> papers) {
        var keysByPaper = new HashMap<String, DoiKey>();
        var errors = new HashMap<String, IllegalArgumentException>();
        for (var paper : papers) {
            if (paper.sourceId() == null) continue;
            try {
                String doi = PaperMetadata.doi(paper.doi());
                if (doi != null) keysByPaper.put(paper.paperId(), new DoiKey(paper.sourceId(), doi));
            } catch (IllegalArgumentException error) {
                errors.put(paper.paperId(), error);
            }
        }
        var keys = keysByPaper.values().stream().distinct().toList();
        var byDoi = keys.isEmpty() ? Map.<DoiKey, List<Candidate>>of() :
                catalog.byDois(keys).stream().collect(Collectors.groupingBy(row -> new DoiKey(row.sourceId(), row.doiKey())));
        var selected = new HashMap<String, List<Candidate>>();
        var fallback = new ArrayList<MatchPaper>();
        for (var paper : papers) {
            DoiKey key = keysByPaper.get(paper.paperId());
            List<Candidate> exact = key == null ? List.of() : byDoi.getOrDefault(key, List.of());
            if (errors.containsKey(paper.paperId())) continue;
            if (exact.isEmpty()) fallback.add(paper);
            else selected.put(paper.paperId(), exact);
        }
        selectTitles(fallback, selected);
        Map<String, String> bibliography = authors(selected);
        Set<String> exactMatches = keysByPaper.entrySet().stream().filter(entry -> byDoi.containsKey(entry.getValue()))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
        return results(papers, selected, bibliography, exactMatches, errors);
    }

    private void selectTitles(List<MatchPaper> papers, Map<String, List<Candidate>> selected) {
        var byTitle = new HashMap<TitleKey, List<String>>();
        for (var paper : papers) {
            if (paper.sourceId() == null || paper.year() == null || paper.title() == null || names(paper.authors()).isEmpty()) continue;
            var key = new TitleKey(paper.sourceId(), paper.year(), PaperMetadata.canonical(paper.title()));
            byTitle.computeIfAbsent(key, ignored -> new ArrayList<>()).add(paper.paperId());
        }
        var ranges = byTitle.keySet().stream().map(key -> new SourceYear(key.sourceId(), key.year())).distinct().toList();
        if (ranges.isEmpty()) return;
        catalog.readTitles(ranges, work -> {
            var key = new TitleKey(work.sourceId(), work.year(), PaperMetadata.canonical(work.title()));
            for (String paperId : byTitle.getOrDefault(key, List.of())) {
                selected.computeIfAbsent(paperId, ignored -> new ArrayList<>()).add(work);
            }
        });
    }

    private Map<String, String> authors(Map<String, List<Candidate>> selected) {
        String[] ids = selected.values().stream().flatMap(List::stream).map(Candidate::workId).distinct().toArray(String[]::new);
        if (ids.length == 0) return Map.of();
        return catalog.candidateAuthors(ids).stream().collect(Collectors.toMap(Authors::workId, Authors::names));
    }

    private Map<String, Selection> results(List<MatchPaper> papers, Map<String, List<Candidate>> selected,
                                           Map<String, String> bibliography, Set<String> exactMatches,
                                           Map<String, IllegalArgumentException> errors) {
        var result = new HashMap<String, Selection>();
        for (var paper : papers) {
            var expected = names(paper.authors());
            var matches = selected.getOrDefault(paper.paperId(), List.of()).stream()
                    .map(candidate -> new Work(candidate.workId(), candidate.year(), candidate.title(), candidate.doi(),
                            bibliography.getOrDefault(candidate.workId(), "")))
                    .filter(work -> exactMatches.contains(paper.paperId()) || expected.equals(names(work.authors())))
                    .toList();
            result.put(paper.paperId(), new Selection(matches, errors.get(paper.paperId())));
        }
        return result;
    }

    private static List<String> names(String authors) {
        return Arrays.stream(PaperMetadata.orderedAuthors(authors).split(";"))
                .filter(value -> !value.isEmpty()).distinct().sorted().toList();
    }

    record Selection(List<Work> works, IllegalArgumentException error) {
        List<Work> requireValid() {
            if (error != null) throw error;
            return works;
        }
    }

    private record TitleKey(String sourceId, int year, String title) {}
}
