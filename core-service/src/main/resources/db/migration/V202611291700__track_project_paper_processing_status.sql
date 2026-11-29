ALTER TABLE project_papers
    DROP CONSTRAINT IF EXISTS project_papers_status_check;

ALTER TABLE project_papers
    ADD CONSTRAINT project_papers_status_check
    CHECK (status IN ('STAGED', 'VALIDATING', 'READY', 'PARTIAL', 'FAILED', 'CANCELLED'));

UPDATE project_papers AS occurrence
SET status = CASE
    WHEN latest.status IN ('QUEUED', 'RUNNING') THEN 'VALIDATING'
    ELSE latest.status
END
FROM (
    SELECT DISTINCT ON (project_id, paper_id, source_id)
        project_id,
        paper_id,
        source_id,
        status
    FROM paper_processing_runs
    ORDER BY project_id, paper_id, source_id, created_at DESC, id DESC
) AS latest
WHERE occurrence.project_id = latest.project_id
  AND occurrence.paper_id = latest.paper_id
  AND occurrence.source_id = latest.source_id
  AND occurrence.linked = true
  AND latest.status IN ('QUEUED', 'RUNNING', 'READY', 'PARTIAL', 'FAILED');
