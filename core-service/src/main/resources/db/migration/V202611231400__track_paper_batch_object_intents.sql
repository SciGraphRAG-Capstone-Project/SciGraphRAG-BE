-- F11 / WF04 / PAP-14 / PAP-BATCH-01: durable object-write intent for crash cleanup.
ALTER TABLE paper_ingestion_batch_items
    ADD CONSTRAINT uq_paper_batch_item_project_id UNIQUE (project_id, id);

CREATE TABLE paper_ingestion_object_intents (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    batch_item_id UUID NOT NULL,
    claim_version INTEGER NOT NULL CHECK (claim_version > 0),
    staging_object_key TEXT NOT NULL CHECK (btrim(staging_object_key) <> ''),
    final_object_key TEXT NOT NULL CHECK (btrim(final_object_key) <> ''),
    content_sha256 CHAR(64) NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    content_bytes BIGINT NOT NULL CHECK (content_bytes > 0),
    mime_type VARCHAR(120) NOT NULL DEFAULT 'application/pdf',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    next_cleanup_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (project_id, batch_item_id) REFERENCES paper_ingestion_batch_items(project_id, id),
    UNIQUE (batch_item_id, claim_version)
);
CREATE INDEX ix_paper_object_intents_cleanup
    ON paper_ingestion_object_intents(next_cleanup_at, id);
