ALTER TABLE research_findings
    ADD COLUMN selection_key VARCHAR(128) NOT NULL DEFAULT 'FULL_RESULT';

ALTER TABLE research_findings
    DROP CONSTRAINT research_findings_project_id_result_snapshot_id_key;

ALTER TABLE research_findings
    ADD CONSTRAINT uq_research_findings_result_selection
    UNIQUE (project_id, result_snapshot_id, selection_key);

CREATE OR REPLACE FUNCTION protect_research_finding_snapshot()
RETURNS trigger AS $$
BEGIN
    IF NEW.project_id IS DISTINCT FROM OLD.project_id
       OR NEW.build_id IS DISTINCT FROM OLD.build_id
       OR NEW.creator_member_id IS DISTINCT FROM OLD.creator_member_id
       OR NEW.result_snapshot_id IS DISTINCT FROM OLD.result_snapshot_id
       OR NEW.result_type IS DISTINCT FROM OLD.result_type
       OR NEW.selection_key IS DISTINCT FROM OLD.selection_key
       OR NEW.title IS DISTINCT FROM OLD.title
       OR NEW.snapshot_json IS DISTINCT FROM OLD.snapshot_json
       OR NEW.snapshot_hash IS DISTINCT FROM OLD.snapshot_hash
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'research finding snapshot is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
