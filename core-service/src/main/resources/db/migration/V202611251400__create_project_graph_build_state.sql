-- F13 / WF05 / DB-D01: current Project-scoped build lineage, independent of removed corpus tables.
CREATE TABLE ai_jobs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    requested_by_member_id UUID NOT NULL,
    job_type VARCHAR(32) NOT NULL CHECK (job_type IN ('BUILD_GRAPH', 'REBUILD_GRAPH')),
    correlation_id UUID NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    failure_code VARCHAR(120),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    UNIQUE (project_id, id),
    UNIQUE (project_id, idempotency_key),
    FOREIGN KEY (project_id, requested_by_member_id) REFERENCES project_members (project_id, id)
);

CREATE TABLE graph_builds (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    ai_job_id UUID NOT NULL UNIQUE,
    build_number INTEGER NOT NULL CHECK (build_number > 0),
    build_mode VARCHAR(16) NOT NULL CHECK (build_mode IN ('BUILD', 'REBUILD')),
    paper_manifest_json JSONB NOT NULL,
    manifest_object_key TEXT NOT NULL CHECK (btrim(manifest_object_key) <> ''),
    manifest_hash CHAR(64) NOT NULL CHECK (manifest_hash ~ '^[0-9a-f]{64}$'),
    ontology_release_id UUID NOT NULL REFERENCES domain_ontology_releases (id),
    pipeline_config_id VARCHAR(255) NOT NULL CHECK (btrim(pipeline_config_id) <> ''),
    graph_schema_version VARCHAR(120),
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'VALIDATING', 'ACTIVE', 'FAILED')),
    quality_summary JSONB,
    active BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    activated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    UNIQUE (project_id, id),
    UNIQUE (project_id, build_number),
    FOREIGN KEY (project_id, ai_job_id) REFERENCES ai_jobs (project_id, id),
    CHECK (jsonb_typeof(paper_manifest_json) = 'array' AND jsonb_array_length(paper_manifest_json) > 0),
    CHECK (NOT active OR (status = 'ACTIVE' AND activated_at IS NOT NULL))
);

CREATE UNIQUE INDEX uq_graph_builds_active_project ON graph_builds (project_id) WHERE active;
CREATE UNIQUE INDEX uq_graph_builds_candidate_project ON graph_builds (project_id)
    WHERE status IN ('QUEUED', 'RUNNING', 'VALIDATING');
CREATE INDEX ix_graph_builds_project_created ON graph_builds (project_id, created_at DESC);
