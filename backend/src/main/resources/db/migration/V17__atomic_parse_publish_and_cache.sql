ALTER TABLE v2_paper ADD COLUMN original_sha256 varchar(64)
    CHECK (original_sha256 ~ '^[0-9a-f]{64}$');

ALTER TABLE v2_parse_artifact
    ADD COLUMN original_sha256 varchar(64) CHECK (original_sha256 ~ '^[0-9a-f]{64}$'),
    ADD COLUMN parser_fingerprint varchar(64) CHECK (parser_fingerprint ~ '^[0-9a-f]{64}$'),
    ADD COLUMN manifest_sha256 varchar(64) CHECK (manifest_sha256 ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT v2_artifact_cache_source UNIQUE (parse_id, original_sha256, parser_fingerprint);

CREATE TABLE v2_parse_cache (
    original_sha256 varchar(64) NOT NULL CHECK (original_sha256 ~ '^[0-9a-f]{64}$'),
    parser_fingerprint varchar(64) NOT NULL CHECK (parser_fingerprint ~ '^[0-9a-f]{64}$'),
    parse_id uuid,
    owner_token uuid,
    lease_until timestamptz,
    PRIMARY KEY (original_sha256, parser_fingerprint),
    FOREIGN KEY (parse_id, original_sha256, parser_fingerprint)
        REFERENCES v2_parse_artifact (parse_id, original_sha256, parser_fingerprint),
    CHECK ((parse_id IS NOT NULL AND owner_token IS NULL AND lease_until IS NULL)
        OR (parse_id IS NULL AND owner_token IS NOT NULL AND lease_until IS NOT NULL))
);
CREATE OR REPLACE VIEW v2_paper_read AS
SELECT v.paper_id, v.legacy, v.source_id, v.publication_year AS year,
       v.title, v.authors, v.doi, v.landing_url AS url, v.provider, v.original_name,
       v.original_path, v.original_type, v.original_size, v.file_revision AS revision,
       v.record_version AS version, (v.archived_at IS NOT NULL) AS archived,
       v.matched_work_id, v.latest_parse_id, v.published_parse_id,
       CASE WHEN v.archived_at IS NOT NULL AND v.latest_parse_id IS NOT NULL AND v.latest_parse_id IS DISTINCT FROM v.published_parse_id THEN 'READY'
            WHEN v.archived_at IS NOT NULL AND v.published_parse_id IS NULL
                 AND v.file_revision = 0 AND v.legacy_status = 'READY' THEN 'READY'
            WHEN v.published_parse_id IS NOT NULL OR (v.file_revision = 0 AND v.legacy_status = 'PUBLISHED') THEN 'PUBLISHED'
            WHEN v.latest_parse_id IS NOT NULL OR (v.file_revision = 0 AND v.legacy_status = 'READY') THEN 'FAILED'
            WHEN EXISTS (SELECT 1 FROM v2_job_item x
                         WHERE x.paper_id = v.paper_id AND x.file_revision = v.file_revision
                           AND x.kind IN ('PARSE', 'PUBLISH') AND x.state = 'FAILED')
                 OR (v.file_revision = 0 AND v.legacy_status = 'FAILED') THEN 'FAILED'
            WHEN (v.file_revision = 0 AND v.legacy_status = 'UNSUPPORTED') OR v.original_type <> 'PDF' THEN 'UNSUPPORTED'
            ELSE 'UNPROCESSED' END AS status,
       v.updated_at
FROM v2_paper v;

ALTER TABLE v2_job_item ADD COLUMN available_at timestamptz;

CREATE INDEX v2_parse_checkpoint_key ON v2_job_item
    ((result->>'originalSha256'), (result->>'parserFingerprint'), (result->>'serviceIdentity'))
    WHERE kind = 'PARSE' AND result IS NOT NULL;
