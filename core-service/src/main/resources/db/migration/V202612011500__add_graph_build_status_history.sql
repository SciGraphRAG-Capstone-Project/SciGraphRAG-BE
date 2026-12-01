CREATE TABLE graph_build_status_history (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    graph_build_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL
        CHECK (status IN ('QUEUED', 'RUNNING', 'VALIDATING', 'ACTIVE', 'FAILED')),
    entered_at TIMESTAMPTZ NOT NULL,
    detail_json JSONB,
    FOREIGN KEY (project_id, graph_build_id)
        REFERENCES graph_builds (project_id, id) ON DELETE CASCADE,
    CHECK (detail_json IS NULL OR jsonb_typeof(detail_json) = 'object')
);

CREATE INDEX ix_graph_build_status_history_build_time
    ON graph_build_status_history (project_id, graph_build_id, entered_at, id);

INSERT INTO graph_build_status_history (id, project_id, graph_build_id, status, entered_at)
SELECT gen_random_uuid(), project_id, id, 'QUEUED', created_at
FROM graph_builds;

INSERT INTO graph_build_status_history (id, project_id, graph_build_id, status, entered_at)
SELECT gen_random_uuid(), project_id, id, status, coalesce(completed_at, created_at)
FROM graph_builds
WHERE status IN ('RUNNING', 'VALIDATING', 'ACTIVE', 'FAILED');
