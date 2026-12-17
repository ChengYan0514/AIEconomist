CREATE INDEX v2_job_items_queued_kind
    ON v2_job_item (kind, job_id, sequence) WHERE state = 'QUEUED';

CREATE INDEX v2_job_import_retries
    ON v2_job (retry_of) WHERE kind = 'ORIGINAL_IMPORT' AND retry_of IS NOT NULL;

CREATE INDEX v2_job_item_import_archive
    ON v2_job_item ((input->>'archive'))
    WHERE kind = 'ORIGINAL_IMPORT' AND input <> '{}'::jsonb;

CREATE TABLE v2_openalex_topic_revision (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    revision bigint NOT NULL DEFAULT 0
);

INSERT INTO v2_openalex_topic_revision DEFAULT VALUES;
