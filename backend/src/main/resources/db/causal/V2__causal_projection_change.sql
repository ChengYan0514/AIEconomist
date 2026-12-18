-- Execute with the causal schema owner, independently of main Flyway.
CREATE TABLE IF NOT EXISTS causal_projection_change (
    revision bigint PRIMARY KEY,
    work_id text NOT NULL,
    old_claim_ids bigint[] NOT NULL,
    new_claim_ids bigint[] NOT NULL
);
