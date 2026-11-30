-- Stable Paper processing version lineage for UI/API consumers.
ALTER TABLE paper_processing_runs
    ADD COLUMN version_number INTEGER,
    ADD COLUMN previous_processing_run_id UUID,
    ADD COLUMN request_idempotency_key VARCHAR(128),
    ADD CONSTRAINT paper_processing_runs_previous_fk
        FOREIGN KEY (previous_processing_run_id) REFERENCES paper_processing_runs (id);

WITH ranked AS (
    SELECT id,
           row_number() OVER (
               PARTITION BY project_id, paper_id
               ORDER BY created_at, id
           ) AS version_number
    FROM paper_processing_runs
)
UPDATE paper_processing_runs AS run
SET version_number = ranked.version_number
FROM ranked
WHERE ranked.id = run.id;

ALTER TABLE paper_processing_runs
    ALTER COLUMN version_number SET NOT NULL,
    ALTER COLUMN version_number SET DEFAULT 1,
    ADD CONSTRAINT paper_processing_runs_version_number_check CHECK (version_number > 0),
    ADD CONSTRAINT uq_paper_processing_version
        UNIQUE (project_id, paper_id, version_number);

CREATE UNIQUE INDEX uq_paper_processing_request_key
    ON paper_processing_runs (project_id, request_idempotency_key)
    WHERE request_idempotency_key IS NOT NULL;

CREATE INDEX ix_paper_processing_versions
    ON paper_processing_runs (project_id, paper_id, version_number DESC);
