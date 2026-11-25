-- F11 / WF04 / PAP-BATCH-01: durable, Project-scoped independent bulk imports.
CREATE TABLE paper_ingestion_batches (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    actor_user_id UUID NOT NULL REFERENCES users(id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','SUCCEEDED','PARTIAL','FAILED','CANCELLED','PARTIALLY_CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    UNIQUE (project_id, id),
    UNIQUE (project_id, idempotency_key)
);
CREATE UNIQUE INDEX uq_paper_ingestion_batch_active_project
    ON paper_ingestion_batches(project_id)
    WHERE status IN ('QUEUED','RUNNING','CANCEL_REQUESTED');

CREATE TABLE paper_ingestion_batch_items (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position BETWEEN 0 AND 99),
    method VARCHAR(32) NOT NULL CHECK (method IN ('DOI','ARXIV_ID','SEARCH_CANDIDATE')),
    reference TEXT NOT NULL CHECK (btrim(reference) <> ''),
    status VARCHAR(32) NOT NULL CHECK (status IN ('CANDIDATE','FETCHING','STAGED','VALIDATING','READY','PARTIAL','FAILED','CANCELLED')),
    paper_id UUID,
    outcome_code VARCHAR(120),
    message TEXT,
    FOREIGN KEY (project_id, batch_id) REFERENCES paper_ingestion_batches(project_id,id),
    FOREIGN KEY (project_id, paper_id) REFERENCES papers(project_id,id),
    UNIQUE (batch_id, position)
);
CREATE INDEX ix_paper_ingestion_batch_items_claim ON paper_ingestion_batch_items(batch_id, status, position);
