-- Reserve generated prefixes before contacting Milvus and recover unpublished writes after crashes.
CREATE TABLE v2_vector_write_attempt (
    job_id uuid NOT NULL,
    sequence integer NOT NULL,
    paper_id varchar(255) NOT NULL,
    collection_name varchar(128) NOT NULL,
    chunk_prefix varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    retry_at timestamptz,
    PRIMARY KEY (job_id, sequence),
    UNIQUE (collection_name, chunk_prefix),
    CHECK (chunk_prefix ~ ':v3:[0-9a-f]{8}:$'
        AND left(chunk_prefix, length(chunk_prefix) - 13) = paper_id
        AND octet_length(paper_id) <= 64)
);

CREATE INDEX v2_vector_write_attempt_retry_idx ON v2_vector_write_attempt (retry_at);
CREATE INDEX v2_vector_write_attempt_paper_idx ON v2_vector_write_attempt (paper_id);
