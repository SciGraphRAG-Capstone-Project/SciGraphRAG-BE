-- F12/F13, WF12/WF05: immutable Core metadata for AI-produced processing artifacts.
CREATE TABLE paper_processing_runs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    paper_id UUID NOT NULL,
    source_id UUID NOT NULL,
    job_id UUID NOT NULL,
    configuration_id VARCHAR(255) NOT NULL CHECK (btrim(configuration_id) <> ''),
    input_sha256 CHAR(64) NOT NULL CHECK (input_sha256 ~ '^[0-9a-f]{64}$'),
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'READY', 'PARTIAL', 'FAILED')),
    parse_artifact_key TEXT,
    parse_artifact_sha256 CHAR(64),
    chunk_artifact_key TEXT,
    chunk_artifact_sha256 CHAR(64),
    language VARCHAR(32),
    machine_readable BOOLEAN,
    issue_codes JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, paper_id, source_id)
        REFERENCES paper_sources (project_id, paper_id, id),
    CHECK (jsonb_typeof(issue_codes) = 'array'),
    CHECK (status NOT IN ('READY', 'PARTIAL') OR
        (parse_artifact_key IS NOT NULL AND btrim(parse_artifact_key) <> '' AND
         parse_artifact_sha256 ~ '^[0-9a-f]{64}$' AND
         chunk_artifact_key IS NOT NULL AND btrim(chunk_artifact_key) <> '' AND
         chunk_artifact_sha256 ~ '^[0-9a-f]{64}$' AND completed_at IS NOT NULL))
);

CREATE INDEX ix_paper_processing_source_latest
    ON paper_processing_runs (project_id, paper_id, source_id, completed_at DESC)
    WHERE status IN ('READY', 'PARTIAL');
