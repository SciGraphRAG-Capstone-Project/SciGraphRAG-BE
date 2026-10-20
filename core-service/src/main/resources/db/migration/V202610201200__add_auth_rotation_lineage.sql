ALTER TABLE auth_sessions
    ADD COLUMN family_id UUID,
    ADD COLUMN parent_session_id UUID,
    ADD COLUMN replaced_by_session_id UUID,
    ADD COLUMN used_at TIMESTAMPTZ;

UPDATE auth_sessions SET family_id = id WHERE family_id IS NULL;

ALTER TABLE auth_sessions
    ALTER COLUMN family_id SET NOT NULL,
    ADD CONSTRAINT fk_auth_sessions_parent
        FOREIGN KEY (parent_session_id) REFERENCES auth_sessions (id),
    ADD CONSTRAINT fk_auth_sessions_replacement
        FOREIGN KEY (replaced_by_session_id) REFERENCES auth_sessions (id),
    ADD CONSTRAINT ck_auth_sessions_rotation_state CHECK (
        (used_at IS NULL AND replaced_by_session_id IS NULL)
        OR (used_at IS NOT NULL AND replaced_by_session_id IS NOT NULL)
    );

CREATE INDEX ix_auth_sessions_family ON auth_sessions (family_id);

ALTER TABLE email_verification_otps
    ADD COLUMN resend_available_at TIMESTAMPTZ;

UPDATE email_verification_otps
SET resend_available_at = created_at
WHERE resend_available_at IS NULL;

ALTER TABLE email_verification_otps
    ALTER COLUMN resend_available_at SET NOT NULL,
    ADD CONSTRAINT ck_email_verification_otps_resend CHECK (
        resend_available_at >= created_at AND resend_available_at < expires_at
    );

CREATE UNIQUE INDEX uq_email_verification_otps_pending
    ON email_verification_otps (normalized_email, purpose)
    WHERE status = 'PENDING';
