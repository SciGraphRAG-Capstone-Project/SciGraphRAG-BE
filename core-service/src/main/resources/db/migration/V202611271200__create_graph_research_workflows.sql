-- F14-F21 / WF06-WF08 / WF14: Core-owned orchestration state for bounded graph research.
CREATE TABLE research_result_snapshots (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    build_id UUID NOT NULL,
    requested_by_member_id UUID NOT NULL,
    result_type VARCHAR(32) NOT NULL CHECK (result_type IN ('SCIENTIFIC_QA', 'HIDDEN_PATH')),
    idempotency_key VARCHAR(128) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    payload_json JSONB,
    payload_hash CHAR(64),
    failure_code VARCHAR(120),
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL,
    UNIQUE (project_id, result_type, idempotency_key),
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, build_id) REFERENCES graph_builds (project_id, id),
    FOREIGN KEY (project_id, requested_by_member_id) REFERENCES project_members (project_id, id),
    CHECK (payload_hash IS NULL OR payload_hash ~ '^[0-9a-f]{64}$'),
    CHECK (
        (status = 'COMPLETED' AND payload_json IS NOT NULL AND payload_hash IS NOT NULL
            AND completed_at IS NOT NULL AND failure_code IS NULL)
        OR (status = 'PENDING' AND payload_json IS NULL AND payload_hash IS NULL
            AND completed_at IS NULL AND failure_code IS NULL)
        OR (status = 'FAILED' AND payload_json IS NULL AND payload_hash IS NULL
            AND completed_at IS NOT NULL AND failure_code IS NOT NULL)
    )
);

CREATE INDEX ix_research_results_project_created
    ON research_result_snapshots (project_id, created_at DESC);
CREATE INDEX ix_research_results_expiry
    ON research_result_snapshots (expires_at) WHERE status <> 'COMPLETED';

CREATE TABLE curation_actions (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    build_id UUID NOT NULL,
    actor_member_id UUID NOT NULL,
    action_type VARCHAR(64) NOT NULL CHECK (action_type IN (
        'MERGE_EXISTING_ENTITIES', 'DELETE_EXISTING_ENTITY', 'DELETE_EXISTING_RELATION',
        'ACCEPT_EXISTING_ASSERTION', 'WITHDRAW_ACCEPTED_ASSERTION'
    )),
    target_id UUID NOT NULL,
    merge_target_entity_id UUID,
    reason VARCHAR(5000) NOT NULL CHECK (btrim(reason) <> ''),
    idempotency_key VARCHAR(128) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    application_status VARCHAR(24) NOT NULL CHECK (application_status IN (
        'RECORDED', 'VALIDATING', 'APPLIED', 'FAILED_VALIDATION', 'FAILED_APPLICATION'
    )),
    correlation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    applied_at TIMESTAMPTZ,
    UNIQUE (project_id, idempotency_key),
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, build_id) REFERENCES graph_builds (project_id, id),
    FOREIGN KEY (project_id, actor_member_id) REFERENCES project_members (project_id, id),
    CHECK ((action_type = 'MERGE_EXISTING_ENTITIES') = (merge_target_entity_id IS NOT NULL)),
    CHECK ((application_status = 'APPLIED') = (applied_at IS NOT NULL))
);

CREATE INDEX ix_curation_actions_project_created
    ON curation_actions (project_id, created_at DESC);

CREATE TABLE research_findings (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    build_id UUID NOT NULL,
    creator_member_id UUID NOT NULL,
    result_snapshot_id UUID NOT NULL,
    result_type VARCHAR(32) NOT NULL CHECK (result_type IN ('SCIENTIFIC_QA', 'HIDDEN_PATH')),
    title VARCHAR(300),
    snapshot_json JSONB NOT NULL,
    snapshot_hash CHAR(64) NOT NULL CHECK (snapshot_hash ~ '^[0-9a-f]{64}$'),
    current_validity VARCHAR(32) NOT NULL CHECK (current_validity IN (
        'STILL_SUPPORTED', 'NO_LONGER_SUPPORTED', 'UNABLE_TO_VERIFY'
    )),
    idempotency_key VARCHAR(128) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    created_at TIMESTAMPTZ NOT NULL,
    validity_checked_at TIMESTAMPTZ,
    check_error VARCHAR(500),
    UNIQUE (project_id, result_snapshot_id),
    UNIQUE (project_id, idempotency_key),
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, build_id) REFERENCES graph_builds (project_id, id),
    FOREIGN KEY (project_id, creator_member_id) REFERENCES project_members (project_id, id),
    FOREIGN KEY (project_id, result_snapshot_id) REFERENCES research_result_snapshots (project_id, id)
);

CREATE INDEX ix_research_findings_project_created
    ON research_findings (project_id, created_at DESC);
CREATE INDEX ix_research_findings_project_validity
    ON research_findings (project_id, current_validity);

CREATE OR REPLACE FUNCTION protect_research_finding_snapshot()
RETURNS trigger AS $$
BEGIN
    IF NEW.project_id IS DISTINCT FROM OLD.project_id
       OR NEW.build_id IS DISTINCT FROM OLD.build_id
       OR NEW.creator_member_id IS DISTINCT FROM OLD.creator_member_id
       OR NEW.result_snapshot_id IS DISTINCT FROM OLD.result_snapshot_id
       OR NEW.result_type IS DISTINCT FROM OLD.result_type
       OR NEW.title IS DISTINCT FROM OLD.title
       OR NEW.snapshot_json IS DISTINCT FROM OLD.snapshot_json
       OR NEW.snapshot_hash IS DISTINCT FROM OLD.snapshot_hash
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'research finding snapshot is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_research_finding_snapshot_immutable
    BEFORE UPDATE ON research_findings
    FOR EACH ROW EXECUTE FUNCTION protect_research_finding_snapshot();
