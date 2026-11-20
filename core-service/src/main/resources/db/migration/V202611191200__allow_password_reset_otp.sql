ALTER TABLE email_verification_otps
    DROP CONSTRAINT IF EXISTS email_verification_otps_purpose_check;

ALTER TABLE email_verification_otps
    ADD CONSTRAINT ck_email_verification_otps_purpose
    CHECK (purpose IN ('REGISTRATION', 'LOGIN', 'EMAIL_CHANGE', 'PASSWORD_RESET'));
