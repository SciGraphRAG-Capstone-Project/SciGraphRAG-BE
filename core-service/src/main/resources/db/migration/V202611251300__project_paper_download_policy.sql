-- F11 / PAP-CONTENT-01: every active Project member can download linked uploads.
-- Preserve immutable historical source rows and past permission overrides.
DO $$
DECLARE
    constraint_name text;
BEGIN
    SELECT conname INTO constraint_name
    FROM pg_constraint
    WHERE conrelid = 'paper_sources'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%uploader_attestation_ref%';
    IF constraint_name IS NULL THEN
        RAISE EXCEPTION 'Expected uploader attestation check constraint on paper_sources';
    END IF;
    EXECUTE format('ALTER TABLE paper_sources DROP CONSTRAINT %I', constraint_name);
END $$;

UPDATE permissions
SET protected_permission = TRUE, customizable = FALSE
WHERE code = 'PAPER_CONTENT_DOWNLOAD';

UPDATE project_role_permissions
SET effect = 'ALLOW'
WHERE permission_id = (SELECT id FROM permissions WHERE code = 'PAPER_CONTENT_DOWNLOAD');
