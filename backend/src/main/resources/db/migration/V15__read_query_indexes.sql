CREATE INDEX v2_paper_active_recent
    ON v2_paper (updated_at DESC NULLS LAST, paper_id)
    WHERE archived_at IS NULL;
CREATE INDEX v2_paper_source_recent
    ON v2_paper (source_id, updated_at DESC NULLS LAST, paper_id)
    WHERE archived_at IS NULL;
CREATE INDEX v2_job_item_state_sequence
    ON v2_job_item (job_id, state, sequence);
CREATE INDEX v2_audit_event_object_recent
    ON v2_audit_event (object_type, object_id, occurred_at DESC, event_id DESC);
