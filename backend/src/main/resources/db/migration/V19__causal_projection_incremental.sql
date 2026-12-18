CREATE TABLE v2_causal_paper_stats (
    work_id text PRIMARY KEY,
    claim_count bigint NOT NULL,
    standard_claim_count bigint NOT NULL,
    variable_count bigint NOT NULL
);

CREATE TABLE v2_causal_projection_state (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    applied_fact_revision bigint,
    applied_topic_version bigint,
    target_topic_version bigint NOT NULL,
    updated_at timestamptz
);

INSERT INTO v2_causal_projection_state (target_topic_version)
SELECT revision FROM v2_openalex_topic_revision WHERE singleton;

CREATE FUNCTION v2_causal_target_topic_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE v2_causal_projection_state SET target_topic_version = NEW.revision WHERE singleton;
    RETURN NEW;
END;
$$;

CREATE TRIGGER v2_causal_topic_revision_changed
AFTER UPDATE OF revision ON v2_openalex_topic_revision
FOR EACH ROW EXECUTE FUNCTION v2_causal_target_topic_version();

ALTER TABLE v2_causal_run
    ADD COLUMN publication_hash varchar(64),
    ADD COLUMN publication_actor varchar(50);

CREATE INDEX v2_causal_run_publishing ON v2_causal_run (run_id) WHERE status = 'PUBLISHING';
