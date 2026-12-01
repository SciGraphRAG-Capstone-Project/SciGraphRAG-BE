-- Researchers propose graph corrections to Curators; Curators escalate accepted proposals to Owners.
ALTER TABLE curation_actions
    DROP CONSTRAINT curation_actions_approval_status_check,
    DROP CONSTRAINT curation_actions_decision_consistency_check;

UPDATE curation_actions
SET approval_status = 'PENDING_OWNER'
WHERE approval_status = 'PENDING';

ALTER TABLE curation_actions
    ADD COLUMN requester_role VARCHAR(32),
    ADD COLUMN curator_reviewed_by_member_id UUID,
    ADD COLUMN curator_reviewed_at TIMESTAMPTZ,
    ADD COLUMN curator_review_reason VARCHAR(5000),
    ADD COLUMN curator_decision_idempotency_key VARCHAR(128),
    ADD COLUMN curator_decision_request_hash CHAR(64);

UPDATE curation_actions ca
SET requester_role = pm.role
FROM project_members pm
WHERE pm.project_id = ca.project_id
  AND pm.id = ca.actor_member_id;

ALTER TABLE curation_actions
    ALTER COLUMN requester_role SET NOT NULL,
    ADD CONSTRAINT curation_actions_requester_role_check
        CHECK (requester_role IN ('OWNER', 'RESEARCHER', 'CURATOR')),
    ADD CONSTRAINT curation_actions_approval_status_check
        CHECK (approval_status IN ('PENDING_CURATOR', 'PENDING_OWNER', 'APPROVED', 'REJECTED')),
    ADD CONSTRAINT curation_actions_curator_reviewer_fk
        FOREIGN KEY (project_id, curator_reviewed_by_member_id)
        REFERENCES project_members (project_id, id),
    ADD CONSTRAINT curation_actions_curator_decision_hash_check
        CHECK (curator_decision_request_hash IS NULL
            OR curator_decision_request_hash ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT curation_actions_curator_decision_consistency_check
        CHECK (
            (curator_reviewed_by_member_id IS NULL
                AND curator_reviewed_at IS NULL
                AND curator_decision_idempotency_key IS NULL
                AND curator_decision_request_hash IS NULL)
            OR
            (curator_reviewed_by_member_id IS NOT NULL
                AND curator_reviewed_at IS NOT NULL
                AND curator_decision_idempotency_key IS NOT NULL
                AND curator_decision_request_hash IS NOT NULL)
        );

CREATE UNIQUE INDEX uq_curation_actions_project_curator_decision_key
    ON curation_actions (project_id, curator_decision_idempotency_key)
    WHERE curator_decision_idempotency_key IS NOT NULL;

CREATE INDEX ix_curation_actions_project_stage_created
    ON curation_actions (project_id, approval_status, requester_role, created_at DESC);

WITH permission_row AS (
    INSERT INTO permissions
        (id, code, name, description, resource_scope, active,
         protected_permission, customizable, created_at)
    VALUES (
        (substr(md5('GRAPH_CURATION_REQUEST'), 1, 8) || '-' ||
         substr(md5('GRAPH_CURATION_REQUEST'), 9, 4) || '-' ||
         substr(md5('GRAPH_CURATION_REQUEST'), 13, 4) || '-' ||
         substr(md5('GRAPH_CURATION_REQUEST'), 17, 4) || '-' ||
         substr(md5('GRAPH_CURATION_REQUEST'), 21, 12))::uuid,
        'GRAPH_CURATION_REQUEST',
        'Request graph correction',
        'Submit evidence-backed graph correction requests through the review workflow',
        'GRAPH', TRUE, FALSE, TRUE, now())
    ON CONFLICT (code) DO UPDATE SET
        name = EXCLUDED.name,
        description = EXCLUDED.description,
        resource_scope = EXCLUDED.resource_scope,
        active = TRUE,
        protected_permission = FALSE,
        customizable = TRUE
    RETURNING id
)
INSERT INTO project_role_permissions (role, permission_id, effect, created_at)
SELECT role_name, permission_row.id, 'ALLOW', now()
FROM permission_row
CROSS JOIN (VALUES ('OWNER'), ('RESEARCHER'), ('CURATOR')) roles(role_name)
ON CONFLICT (role, permission_id) DO UPDATE SET effect = 'ALLOW';

-- Researchers need the read-only scientific review surface to inspect assertions before proposing a correction.
UPDATE project_role_permissions role_permission
SET effect = 'ALLOW'
FROM permissions permission
WHERE role_permission.permission_id = permission.id
  AND role_permission.role = 'RESEARCHER'
  AND permission.code = 'GRAPH_REVIEW';
