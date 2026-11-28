-- V7 backfilled historical rows from original_file using COALESCE(updated_at, created_at, now()),
-- assigning the migration timestamp to legacy rows whose original timestamps were NULL.
-- That caused untouched untitled legacy papers to sort ahead of genuinely recent papers under
-- ORDER BY updated_at DESC NULLS LAST, paper_id.
-- Allow NULL updated_at for legacy papers and restore NULL where original_file had no timestamps
-- and the paper has not been modified in v2 since backfill.

ALTER TABLE v2_paper
    ALTER COLUMN updated_at DROP NOT NULL;

ALTER TABLE v2_paper
    ADD CONSTRAINT v2_paper_non_legacy_updated_at CHECK (legacy OR updated_at IS NOT NULL);

DO $$
BEGIN
    IF to_regclass(format('%I.original_file', current_schema())) IS NOT NULL THEN
        UPDATE v2_paper v
        SET updated_at = NULL
        FROM original_file f
        WHERE f.file_id = v.paper_id
          AND v.legacy
          AND v.file_revision = 0
          AND v.record_version = 1
          AND v.latest_parse_id IS NULL
          AND v.published_parse_id IS NULL
          AND v.updated_at = v.created_at
          AND f.updated_at IS NULL
          AND f.created_at IS NULL;
    END IF;
END $$;
