package com.paperflow.vector;

import com.paperflow.vector.VectorIndex.LegacyChunk;
import com.paperflow.vector.model.VectorRows.LegacyClaim;
import com.paperflow.vector.model.VectorRows.PaperSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record LegacyVectorMatch(Kind kind, LegacyClaim claim) {
    enum Kind { CLAIM, MISSING, CONFLICT, INCOMPLETE }
    private static final String VERSION = ":v3:";

    static LegacyVectorMatch resolve(PaperSnapshot paper, Map<String, List<LegacyChunk>> groups,
                                     Map<String, Set<String>> owners) {
        String key = keys(paper).stream().filter(groups::containsKey).findFirst().orElse(null);
        if (key == null) return new LegacyVectorMatch(Kind.MISSING, null);
        if (!owners.getOrDefault(key, Set.of()).equals(Set.of(paper.paperId()))) {
            return new LegacyVectorMatch(Kind.CONFLICT, null);
        }
        var rows = groups.get(key);
        var indexes = new BitSet();
        LegacyChunk first = null;
        for (var row : rows) {
            int sequence = Integer.parseInt(row.id().substring(row.id().length() - 6));
            indexes.set(sequence);
            if (sequence == 0) first = row;
        }
        if (first == null || indexes.cardinality() != indexes.length() || indexes.cardinality() != rows.size()) {
            return new LegacyVectorMatch(Kind.INCOMPLETE, null);
        }
        if ((!first.sourceId().isBlank() && paper.sourceId() != null && !first.sourceId().equals(paper.sourceId()))
                || (first.year() != 0 && paper.year() != null && first.year() != paper.year())) {
            return new LegacyVectorMatch(Kind.CONFLICT, null);
        }
        return new LegacyVectorMatch(Kind.CLAIM,
                new LegacyClaim(paper.paperId(), paper.snapshotHash(), paper.version(), key + VERSION, rows.size()));
    }

    static boolean legacyId(LegacyChunk row) {
        String prefix = row.workId() + VERSION;
        return row.id().startsWith(prefix) && row.id().substring(prefix.length()).matches("[0-9]{6}");
    }

    static List<String> keys(PaperSnapshot paper) {
        var keys = new LinkedHashSet<String>();
        keys.add(paper.paperId());
        if (paper.legacy() && paper.matchedWorkId() != null) keys.add(paper.matchedWorkId());
        return keys.stream().filter(key -> key.getBytes(StandardCharsets.UTF_8).length <= 64).toList();
    }

}
