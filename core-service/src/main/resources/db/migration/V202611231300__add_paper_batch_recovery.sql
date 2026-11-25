-- F11 / WF04 / PAP-14 / PAP-BATCH-01: durable cancellation and fenced item recovery.
ALTER TABLE paper_ingestion_batch_items
    ADD COLUMN claim_version INTEGER NOT NULL DEFAULT 0 CHECK (claim_version >= 0),
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN finalization_started_at TIMESTAMPTZ;
CREATE INDEX ix_paper_batch_items_recovery
    ON paper_ingestion_batch_items(status, next_attempt_at, lease_until);
