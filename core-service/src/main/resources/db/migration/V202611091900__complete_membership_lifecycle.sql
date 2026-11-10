-- CORE-201..203: close invitation concurrency, ownership transfer, and recovery persistence.

WITH ranked_pending AS (
    SELECT id,
           row_number() OVER (
               PARTITION BY project_id, lower(invitee_email_snapshot)
               ORDER BY created_at, id
           ) AS duplicate_rank
    FROM project_invitations
    WHERE status = 'PENDING'
)
UPDATE project_invitations invitation
SET status = 'REVOKED'
FROM ranked_pending pending
WHERE invitation.id = pending.id
  AND pending.duplicate_rank > 1;

DROP INDEX IF EXISTS ix_project_invitations_pending_email;
CREATE UNIQUE INDEX uq_project_invitations_pending_email
    ON project_invitations (project_id, lower(invitee_email_snapshot))
    WHERE status = 'PENDING';

ALTER TABLE project_members
    ADD CONSTRAINT uq_project_members_project_and_id UNIQUE (project_id, id);

CREATE TABLE project_ownership_transfers (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    current_owner_member_id UUID NOT NULL,
    target_member_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL
        CHECK (status IN ('PENDING_ACCEPTANCE', 'ACCEPTED')),
    created_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    CONSTRAINT fk_project_ownership_transfer_current_owner
        FOREIGN KEY (project_id, current_owner_member_id)
        REFERENCES project_members (project_id, id),
    CONSTRAINT fk_project_ownership_transfer_target
        FOREIGN KEY (project_id, target_member_id)
        REFERENCES project_members (project_id, id),
    CONSTRAINT ck_project_ownership_transfer_distinct_members
        CHECK (current_owner_member_id <> target_member_id),
    CONSTRAINT ck_project_ownership_transfer_terminal_time
        CHECK (
            (status = 'PENDING_ACCEPTANCE' AND accepted_at IS NULL)
            OR (status = 'ACCEPTED' AND accepted_at IS NOT NULL)
        )
);

CREATE UNIQUE INDEX uq_project_ownership_transfers_pending_project
    ON project_ownership_transfers (project_id)
    WHERE status = 'PENDING_ACCEPTANCE';

CREATE TABLE ownership_recovery_cases (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    unavailable_owner_member_id UUID NOT NULL,
    requested_by_member_id UUID NOT NULL,
    evidence_reference VARCHAR(500) NOT NULL CHECK (btrim(evidence_reference) <> ''),
    status VARCHAR(32) NOT NULL
        CHECK (status IN ('REQUESTED', 'APPROVED', 'APPLIED', 'CANCELLED', 'EXPIRED')),
    approved_by_admin_user_id UUID REFERENCES users (id),
    applied_by_admin_user_id UUID REFERENCES users (id),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    approved_at TIMESTAMPTZ,
    applied_at TIMESTAMPTZ,
    cancelled_at TIMESTAMPTZ,
    CONSTRAINT fk_ownership_recovery_unavailable_owner
        FOREIGN KEY (project_id, unavailable_owner_member_id)
        REFERENCES project_members (project_id, id),
    CONSTRAINT fk_ownership_recovery_requester
        FOREIGN KEY (project_id, requested_by_member_id)
        REFERENCES project_members (project_id, id),
    CONSTRAINT ck_ownership_recovery_expiry
        CHECK (expires_at = created_at + INTERVAL '7 days'),
    CONSTRAINT ck_ownership_recovery_distinct_admins
        CHECK (
            applied_by_admin_user_id IS NULL
            OR approved_by_admin_user_id IS DISTINCT FROM applied_by_admin_user_id
        ),
    CONSTRAINT ck_ownership_recovery_state_fields
        CHECK (
            (status = 'REQUESTED'
                AND approved_by_admin_user_id IS NULL AND applied_by_admin_user_id IS NULL
                AND approved_at IS NULL AND applied_at IS NULL AND cancelled_at IS NULL)
            OR (status = 'APPROVED'
                AND approved_by_admin_user_id IS NOT NULL AND applied_by_admin_user_id IS NULL
                AND approved_at IS NOT NULL AND applied_at IS NULL AND cancelled_at IS NULL)
            OR (status = 'APPLIED'
                AND approved_by_admin_user_id IS NOT NULL AND applied_by_admin_user_id IS NOT NULL
                AND approved_at IS NOT NULL AND applied_at IS NOT NULL AND cancelled_at IS NULL)
            OR (status = 'CANCELLED'
                AND approved_by_admin_user_id IS NULL AND applied_by_admin_user_id IS NULL
                AND approved_at IS NULL AND applied_at IS NULL AND cancelled_at IS NOT NULL)
            OR (status = 'EXPIRED'
                AND applied_by_admin_user_id IS NULL AND applied_at IS NULL AND cancelled_at IS NULL)
        )
);

CREATE UNIQUE INDEX uq_ownership_recovery_open_project
    ON ownership_recovery_cases (project_id)
    WHERE status IN ('REQUESTED', 'APPROVED');

CREATE INDEX ix_ownership_recovery_expiry
    ON ownership_recovery_cases (status, expires_at);
