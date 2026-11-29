ALTER TABLE project_papers
    DROP CONSTRAINT IF EXISTS project_papers_status_check;

ALTER TABLE project_papers
    ADD CONSTRAINT project_papers_status_check
    CHECK (status IN (
        'STAGED', 'VALIDATING', 'PROCESSING', 'READY', 'PARTIAL', 'FAILED', 'CANCELLED'
    ));
