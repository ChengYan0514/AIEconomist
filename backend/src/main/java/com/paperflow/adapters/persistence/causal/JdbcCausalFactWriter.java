package com.paperflow.adapters.persistence.causal;

import com.paperflow.causal.extraction.CausalExtractionModels.ClaimPayloadRow;
import com.paperflow.causal.extraction.CausalFactWriter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static com.paperflow.adapters.persistence.causal.CausalFactSql.bigintArray;

public final class JdbcCausalFactWriter implements CausalFactWriter {
    private static final int MAX_ATTEMPTS = 3;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CausalEvidenceBatch evidence;

    public JdbcCausalFactWriter(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactions.getTransactionManager());
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.evidence = new CausalEvidenceBatch(jdbc);
    }

    @Override
    public Receipt findReceipt(UUID runId) {
        return jdbc.query("""
                SELECT payload_hash, work_id, row_count FROM causal_publication_receipt WHERE publication_id = ?
                """, (rs, i) -> new Receipt(rs.getString(1), rs.getString(2), rs.getInt(3)), runId.toString())
                .stream().findFirst().orElse(null);
    }

    @Override
    public PublishOutcome publishIdempotently(UUID runId, String workId, String payloadHash, List<ClaimPayloadRow> rows) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transactions.execute(status -> publish(runId, workId, payloadHash, rows));
            } catch (RuntimeException error) {
                if (attempt == MAX_ATTEMPTS || !retryable(error)) throw error;
            }
        }
    }

    private PublishOutcome publish(UUID runId, String workId, String payloadHash, List<ClaimPayloadRow> rows) {
        lock("causal_pub", runId.toString());
        Receipt receipt = findReceipt(runId);
        if (receipt != null) {
            receipt.verify(workId, payloadHash);
            return new PublishOutcome(true, receipt.rowCount());
        }
        lock("causal_facts", workId);
        var changes = evidence.write(workId, rows);
        jdbc.update("""
                INSERT INTO causal_publication_receipt (publication_id, payload_hash, work_id, row_count)
                VALUES (?, ?, ?, ?)
                """, runId.toString(), payloadHash, workId, rows.size());
        boolean recordChanges = CausalFactSql.hasChangeLog(jdbc);
        long revision = jdbc.queryForObject("""
                INSERT INTO causal_dataset_revision (id, revision) VALUES (1, 1)
                ON CONFLICT (id) DO UPDATE SET revision = causal_dataset_revision.revision + 1, updated_at = clock_timestamp()
                RETURNING revision
                """, Long.class);
        if (recordChanges) {
            jdbc.update("""
                    INSERT INTO causal_projection_change (revision, work_id, old_claim_ids, new_claim_ids)
                    VALUES (?, ?, ?, ?)
                    """, revision, workId, bigintArray(changes.oldIds()), bigintArray(changes.newIds()));
        }
        return new PublishOutcome(false, rows.size());
    }

    private void lock(String namespace, String key) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?), hashtext(?))", Object.class, namespace, key);
    }

    private static boolean retryable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                for (Throwable item : sql) {
                    if (item instanceof SQLException detail &&
                            ("40P01".equals(detail.getSQLState()) || "40001".equals(detail.getSQLState()))) return true;
                }
            }
        }
        return false;
    }
}
