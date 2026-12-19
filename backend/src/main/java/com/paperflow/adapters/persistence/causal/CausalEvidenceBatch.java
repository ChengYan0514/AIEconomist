package com.paperflow.adapters.persistence.causal;

import com.paperflow.causal.extraction.CausalExtractionModels.ClaimPayloadRow;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

final class CausalEvidenceBatch {
    private final JdbcTemplate jdbc;

    CausalEvidenceBatch(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Changes(Collection<Long> oldIds, Collection<Long> newIds) {}
    private record Relation(String cause, String effect) {}
    private record Evidence(long recordId, long claimId) {}

    Changes write(String workId, List<ClaimPayloadRow> rows) {
        var existing = existingEvidence(workId);
        var claimIds = resolveClaims(rows);
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        var byRelation = new LinkedHashMap<Relation, ClaimPayloadRow>();
        rows.forEach(row -> byRelation.put(new Relation(row.cause(), row.effect()), row));
        for (var entry : byRelation.entrySet()) {
            var row = entry.getValue();
            long id = claimIds.get(row.claimHash());
            var old = existing.get(entry.getKey());
            if (old == null) inserts.add(insertArgs(workId, id, row));
            else updates.add(updateArgs(workId, id, row, old.recordId()));
        }
        jdbc.batchUpdate("""
                INSERT INTO paper_claim_table (paper_id, claim_id, sign_of_impact, type_of_relationship,
                    claim, cause, cause_score, effect, effect_score, evidence, causal_inference_method,
                    evidence_method_other_description, is_main_contribution, level_of_tentativeness,
                    sources_of_exogenous_variation, statistical_significance)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, inserts);
        jdbc.batchUpdate("""
                UPDATE paper_claim_table SET claim_id = ?, sign_of_impact = ?, type_of_relationship = ?,
                    claim = ?, cause_score = ?, effect_score = ?, evidence = ?, causal_inference_method = ?,
                    evidence_method_other_description = ?, is_main_contribution = ?, level_of_tentativeness = ?,
                    sources_of_exogenous_variation = ?, statistical_significance = ?
                WHERE record_id = ? AND paper_id = ?
                """, updates);
        return new Changes(existing.values().stream().map(Evidence::claimId).distinct().sorted().toList(),
                byRelation.values().stream().map(row -> claimIds.get(row.claimHash())).distinct().sorted().toList());
    }

    private Map<Relation, Evidence> existingEvidence(String workId) {
        Map<Relation, Evidence> rows = new HashMap<>();
        jdbc.query("SELECT cause, effect, record_id, claim_id FROM paper_claim_table WHERE paper_id = ?", rs -> {
            var key = new Relation(rs.getString(1), rs.getString(2));
            if (rows.putIfAbsent(key, new Evidence(rs.getLong(3), rs.getLong(4))) != null) {
                throw new IllegalStateException("LEGACY_DUPLICATE_RELATION: 历史存在重复关系键，已拒绝覆盖");
            }
        }, workId);
        return rows;
    }

    private Map<String, Long> resolveClaims(List<ClaimPayloadRow> rows) {
        if (rows.isEmpty()) return Map.of();
        var claims = new TreeMap<String, ClaimPayloadRow>();
        rows.forEach(row -> claims.putIfAbsent(row.claimHash(), row));
        jdbc.batchUpdate("""
                INSERT INTO claim_table (cause_standard, effect_standard, claim_hash)
                VALUES (?, ?, ?) ON CONFLICT (claim_hash) DO NOTHING
                """, claims.values(), 500, (ps, row) -> {
            ps.setString(1, row.claimCause());
            ps.setString(2, row.claimEffect());
            ps.setString(3, row.claimHash());
        });
        // A new READ COMMITTED statement can see the winner of a concurrent insert.
        var hashes = JdbcCausalWorkMetaQuery.textArrayParam(claims.keySet().toArray(String[]::new));
        Map<String, Long> ids = jdbc.query("SELECT claim_hash, claim_id FROM claim_table WHERE claim_hash = ANY(?)",
                rs -> {
                    Map<String, Long> result = new HashMap<>();
                    while (rs.next()) result.put(rs.getString(1), rs.getLong(2));
                    return result;
                }, hashes);
        if (!ids.keySet().equals(claims.keySet())) throw new IllegalStateException("无法获取全部 claim_id");
        return ids;
    }

    private static Object[] insertArgs(String workId, long id, ClaimPayloadRow row) {
        return new Object[]{workId, id, row.signOfImpact(), row.typeOfRelationship(), row.claim(), row.cause(),
                row.causeScore(), row.effect(), row.effectScore(), row.evidence(), row.causalInferenceMethod(),
                row.evidenceMethodOtherDescription(), row.isMainContribution(), row.levelOfTentativeness(),
                row.sourcesOfExogenousVariation(), row.statisticalSignificance()};
    }

    private static Object[] updateArgs(String workId, long id, ClaimPayloadRow row, long recordId) {
        return new Object[]{id, row.signOfImpact(), row.typeOfRelationship(), row.claim(),
                row.causeScore(), row.effectScore(), row.evidence(), row.causalInferenceMethod(),
                row.evidenceMethodOtherDescription(), row.isMainContribution(), row.levelOfTentativeness(),
                row.sourcesOfExogenousVariation(), row.statisticalSignificance(), recordId, workId};
    }
}
