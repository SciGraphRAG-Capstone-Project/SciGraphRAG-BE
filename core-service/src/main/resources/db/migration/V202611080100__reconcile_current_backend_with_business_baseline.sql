-- Forward-only reconciliation for the AUTH/PRJ/MEM scope implemented by Core.
-- Legacy commercial, corpus and topic-profile rows remain historical data, but no current
-- Project row keeps an active Topic Profile pointer and no current runtime uses those tables.

ALTER TABLE users ADD COLUMN soft_deleted_at TIMESTAMPTZ;
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_status_check;
UPDATE users SET status = 'SUSPENDED' WHERE status IN ('LOCKED', 'DISABLED');
ALTER TABLE users ADD CONSTRAINT users_status_check
    CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED'));
CREATE INDEX ix_users_soft_deleted_at ON users (soft_deleted_at)
    WHERE soft_deleted_at IS NOT NULL;

ALTER TABLE projects ADD COLUMN research_domain_id UUID REFERENCES research_domains (id);
UPDATE projects p
SET research_domain_id = tp.research_domain_id
FROM project_topic_profiles tp
WHERE p.active_topic_profile_id = tp.id AND p.research_domain_id IS NULL;
ALTER TABLE projects DROP CONSTRAINT IF EXISTS fk_projects_active_topic_profile;
ALTER TABLE projects DROP COLUMN active_topic_profile_id;
ALTER TABLE projects
    ADD COLUMN deleted_at TIMESTAMPTZ,
    ADD COLUMN purge_after TIMESTAMPTZ,
    ADD COLUMN pre_delete_status VARCHAR(32);
ALTER TABLE projects DROP CONSTRAINT IF EXISTS projects_status_check;
ALTER TABLE projects ADD CONSTRAINT projects_status_check
    CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED', 'RECYCLE_BIN', 'PURGED'));
ALTER TABLE projects ADD CONSTRAINT projects_domain_readiness_check
    CHECK (status NOT IN ('ACTIVE', 'ARCHIVED') OR research_domain_id IS NOT NULL);
ALTER TABLE projects ADD CONSTRAINT projects_recycle_bin_check
    CHECK (
        (status <> 'RECYCLE_BIN')
        OR (
            deleted_at IS NOT NULL
            AND purge_after = deleted_at + INTERVAL '30 days'
            AND pre_delete_status IN ('DRAFT', 'ACTIVE', 'ARCHIVED')
        )
    );
ALTER TABLE projects ADD CONSTRAINT projects_pre_delete_status_check
    CHECK (pre_delete_status IS NULL OR pre_delete_status IN ('DRAFT', 'ACTIVE', 'ARCHIVED'));

CREATE OR REPLACE FUNCTION enforce_project_business_baseline()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.research_domain_id IS DISTINCT FROM OLD.research_domain_id
       AND OLD.status <> 'DRAFT' THEN
        RAISE EXCEPTION 'research domain can only change while project is DRAFT'
            USING ERRCODE = 'check_violation';
    END IF;

    IF OLD.status = 'ARCHIVED'
       AND (NEW.name IS DISTINCT FROM OLD.name OR NEW.description IS DISTINCT FROM OLD.description) THEN
        RAISE EXCEPTION 'archived project metadata is read-only'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_projects_business_baseline
    BEFORE UPDATE ON projects
    FOR EACH ROW EXECUTE FUNCTION enforce_project_business_baseline();

ALTER TABLE project_invitations ALTER COLUMN invitee_user_id DROP NOT NULL;
ALTER TABLE project_invitations DROP CONSTRAINT IF EXISTS project_invitations_status_check;
UPDATE project_invitations SET status = 'DECLINED' WHERE status = 'REJECTED';
UPDATE project_invitations SET status = 'REVOKED' WHERE status = 'WITHDRAWN';
ALTER TABLE project_invitations ADD CONSTRAINT project_invitations_status_check
    CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'REVOKED'));
ALTER TABLE project_invitations DROP CONSTRAINT IF EXISTS ck_project_invitations_expiry;
ALTER TABLE project_invitations ADD CONSTRAINT ck_project_invitations_expiry
    CHECK (status <> 'PENDING' OR expires_at = created_at + INTERVAL '7 days');
DROP INDEX IF EXISTS uq_project_invitations_pending_user;
-- MSR-MEM-INV-01 is unresolved. Keep a lookup index, but do not freeze a duplicate-pending
-- invitation outcome with a database uniqueness constraint.
CREATE INDEX ix_project_invitations_pending_email
    ON project_invitations (project_id, lower(invitee_email_snapshot))
    WHERE status = 'PENDING';

ALTER TABLE project_members DROP CONSTRAINT IF EXISTS uq_project_members_project_user;
ALTER TABLE project_members DROP CONSTRAINT IF EXISTS project_members_status_check;
ALTER TABLE project_members ADD CONSTRAINT project_members_status_check
    CHECK (status IN ('ACTIVE', 'REMOVED', 'LEFT'));
CREATE UNIQUE INDEX uq_project_members_active_user
    ON project_members (project_id, user_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uq_project_members_source_invitation
    ON project_members (invitation_id) WHERE invitation_id IS NOT NULL;
ALTER TABLE project_members ADD CONSTRAINT project_members_terminal_timestamp_check
    CHECK (
        (status = 'ACTIVE' AND removed_at IS NULL)
        OR (status IN ('LEFT', 'REMOVED') AND removed_at IS NOT NULL)
    );

ALTER TABLE permissions
    ADD COLUMN protected_permission BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN customizable BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE permissions ADD CONSTRAINT permissions_override_policy_check
    CHECK (NOT (protected_permission AND customizable));

UPDATE permissions SET active = FALSE;

WITH canonical(code, name, scope, protected_permission, customizable) AS (
    VALUES
      ('PROJECT_VIEW', 'View project', 'PROJECT', TRUE, FALSE),
      ('PROJECT_METADATA_EDIT', 'Edit project metadata', 'PROJECT', FALSE, TRUE),
      ('PROJECT_LIFECYCLE_MANAGE', 'Manage project lifecycle', 'PROJECT', TRUE, FALSE),
      ('MEMBER_MANAGE', 'Manage members', 'MEMBERSHIP', TRUE, FALSE),
      ('OWNERSHIP_TRANSFER', 'Transfer ownership', 'MEMBERSHIP', TRUE, FALSE),
      ('PAPER_SEARCH', 'Search papers', 'PAPER', FALSE, TRUE),
      ('PAPER_INGEST', 'Ingest papers', 'PAPER', FALSE, TRUE),
      ('PAPER_REPROCESS', 'Reprocess papers', 'PAPER', FALSE, TRUE),
      ('PAPER_INGEST_CANCEL', 'Cancel paper ingestion', 'PAPER', FALSE, TRUE),
      ('PAPER_UNLINK', 'Unlink paper', 'PAPER', TRUE, FALSE),
      ('PAPER_CONTENT_VIEW', 'View paper content', 'PAPER', FALSE, TRUE),
      ('PAPER_CONTENT_DOWNLOAD', 'Download paper content', 'PAPER', FALSE, TRUE),
      ('GRAPH_BUILD_INITIATE', 'Initiate graph build', 'GRAPH', TRUE, FALSE),
      ('GRAPH_VIEW', 'View graph', 'GRAPH', FALSE, TRUE),
      ('GRAPH_EVIDENCE_VIEW', 'View graph evidence', 'GRAPH', FALSE, TRUE),
      ('GRAPH_QA', 'Query graph', 'GRAPH', FALSE, TRUE),
      ('GRAPH_HIDDEN_PATH_DISCOVER', 'Discover hidden paths', 'GRAPH', FALSE, TRUE),
      ('GRAPH_REVIEW', 'Review graph', 'GRAPH', FALSE, TRUE),
      ('GRAPH_CURATE', 'Curate graph', 'GRAPH', FALSE, TRUE),
      ('FINDING_VIEW', 'View findings', 'FINDING', FALSE, TRUE),
      ('FINDING_MANAGE', 'Manage findings', 'FINDING', FALSE, TRUE)
)
INSERT INTO permissions
    (id, code, name, description, resource_scope, active,
     protected_permission, customizable, created_at)
SELECT (substr(md5(code), 1, 8) || '-' || substr(md5(code), 9, 4) || '-' ||
        substr(md5(code), 13, 4) || '-' || substr(md5(code), 17, 4) || '-' ||
        substr(md5(code), 21, 12))::uuid,
       code, name, 'Canonical business-baseline permission', scope, TRUE,
       protected_permission, customizable, now()
FROM canonical
ON CONFLICT (code) DO UPDATE SET
    name = EXCLUDED.name,
    description = EXCLUDED.description,
    resource_scope = EXCLUDED.resource_scope,
    active = TRUE,
    protected_permission = EXCLUDED.protected_permission,
    customizable = EXCLUDED.customizable;

DELETE FROM project_member_permission_overrides override_row
USING permissions permission
WHERE override_row.permission_id = permission.id
  AND (permission.active = FALSE OR permission.customizable = FALSE);

DELETE FROM project_role_permissions;

INSERT INTO project_role_permissions (role, permission_id, effect, created_at)
SELECT role_name, p.id,
       CASE
         WHEN role_name = 'OWNER' THEN 'ALLOW'
         WHEN role_name = 'RESEARCHER' AND p.code IN (
           'PROJECT_VIEW', 'PAPER_SEARCH', 'PAPER_INGEST', 'PAPER_REPROCESS',
           'PAPER_INGEST_CANCEL', 'PAPER_CONTENT_VIEW', 'PAPER_CONTENT_DOWNLOAD',
           'GRAPH_VIEW', 'GRAPH_EVIDENCE_VIEW', 'GRAPH_QA',
           'GRAPH_HIDDEN_PATH_DISCOVER', 'FINDING_VIEW', 'FINDING_MANAGE') THEN 'ALLOW'
         WHEN role_name = 'CURATOR' AND p.code IN (
           'PROJECT_VIEW', 'PAPER_CONTENT_VIEW', 'GRAPH_VIEW', 'GRAPH_EVIDENCE_VIEW',
           'GRAPH_REVIEW', 'GRAPH_CURATE', 'FINDING_VIEW') THEN 'ALLOW'
         ELSE 'DENY'
       END,
       now()
FROM permissions p
CROSS JOIN (VALUES ('OWNER'), ('RESEARCHER'), ('CURATOR')) roles(role_name)
WHERE p.active = TRUE;

CREATE OR REPLACE FUNCTION enforce_customizable_permission_override()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM permissions permission
        WHERE permission.id = NEW.permission_id
          AND permission.active = TRUE
          AND permission.customizable = TRUE
          AND permission.protected_permission = FALSE
    ) THEN
        RAISE EXCEPTION 'permission override requires an active customizable permission'
            USING ERRCODE = 'check_violation';
    END IF;

    IF btrim(NEW.reason) = '' THEN
        RAISE EXCEPTION 'permission override reason must not be blank'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_project_member_permission_override_policy
    BEFORE INSERT OR UPDATE ON project_member_permission_overrides
    FOR EACH ROW EXECUTE FUNCTION enforce_customizable_permission_override();
