-- Curator mutations require an explicit Owner decision before they can reach the graph provider.
ALTER TABLE curation_actions
    ADD COLUMN approval_status VARCHAR(24) NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN detail_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN reviewed_by_member_id UUID,
    ADD COLUMN reviewed_at TIMESTAMPTZ,
    ADD COLUMN review_reason VARCHAR(5000),
    ADD COLUMN decision_idempotency_key VARCHAR(128),
    ADD COLUMN decision_request_hash CHAR(64),
    ADD CONSTRAINT curation_actions_approval_status_check
        CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    ADD CONSTRAINT curation_actions_reviewer_fk
        FOREIGN KEY (project_id, reviewed_by_member_id)
        REFERENCES project_members (project_id, id),
    ADD CONSTRAINT curation_actions_decision_hash_check
        CHECK (decision_request_hash IS NULL OR decision_request_hash ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT curation_actions_decision_consistency_check
        CHECK (
            (approval_status = 'PENDING'
                AND reviewed_by_member_id IS NULL AND reviewed_at IS NULL
                AND decision_idempotency_key IS NULL AND decision_request_hash IS NULL)
            OR
            (approval_status IN ('APPROVED', 'REJECTED')
                AND (
                    (reviewed_by_member_id IS NULL AND reviewed_at IS NULL
                        AND decision_idempotency_key IS NULL AND decision_request_hash IS NULL)
                    OR
                    (reviewed_by_member_id IS NOT NULL AND reviewed_at IS NOT NULL
                        AND decision_idempotency_key IS NOT NULL
                        AND decision_request_hash IS NOT NULL)
                ))
        );

CREATE UNIQUE INDEX uq_curation_actions_project_decision_key
    ON curation_actions (project_id, decision_idempotency_key)
    WHERE decision_idempotency_key IS NOT NULL;

CREATE INDEX ix_curation_actions_project_approval_created
    ON curation_actions (project_id, approval_status, created_at DESC);
