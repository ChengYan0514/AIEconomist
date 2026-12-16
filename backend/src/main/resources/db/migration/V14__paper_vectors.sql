CREATE TABLE v2_paper_vector (
    paper_id varchar(255) PRIMARY KEY REFERENCES v2_paper (paper_id),
    state varchar(16) NOT NULL CHECK (state IN ('INDEXED', 'FAILED', 'REMOVED')),
    source varchar(16) CHECK (source IN ('PLATFORM', 'LEGACY')),
    vector_version bigint NOT NULL DEFAULT 1 CHECK (vector_version > 0),
    chunk_prefix varchar(128),
    chunk_count integer NOT NULL DEFAULT 0 CHECK (chunk_count >= 0),
    snapshot_hash varchar(32) NOT NULL,
    content_hash varchar(32),
    collection_name varchar(128) NOT NULL,
    model_name varchar(128),
    cleanup_pending boolean NOT NULL DEFAULT false,
    cleanup_targets jsonb NOT NULL DEFAULT '{}'::jsonb,
    last_error text,
    vectorized_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((state = 'INDEXED') = (chunk_prefix IS NOT NULL AND chunk_count > 0 AND source IS NOT NULL)),
    CHECK (cleanup_pending = (cleanup_targets <> '{}'::jsonb))
);

CREATE INDEX v2_paper_vector_state_idx ON v2_paper_vector (state, updated_at DESC);
CREATE INDEX v2_paper_vector_cleanup_idx ON v2_paper_vector (updated_at) WHERE cleanup_pending;

ALTER TABLE v2_job DROP CONSTRAINT v2_job_kind_check;
ALTER TABLE v2_job ADD CONSTRAINT v2_job_kind_check
    CHECK (kind IN ('ORIGINAL_IMPORT', 'PARSE', 'PUBLISH', 'METADATA', 'MATCH', 'VECTORIZE', 'VECTOR_SYNC'));
