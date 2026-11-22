-- F11 / WF04 / PAP-IDENTITY-01: preserve Project-scoped identity and immutable source lineage.
ALTER TABLE project_members ADD CONSTRAINT uq_project_members_project_id UNIQUE (project_id, id);
CREATE TABLE papers (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    canonical_title TEXT NOT NULL CHECK (btrim(canonical_title) <> ''),
    content_sha256 CHAR(64) NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    normalized_doi VARCHAR(500),
    normalized_arxiv_id VARCHAR(200),
    provider VARCHAR(100),
    normalized_provider_id VARCHAR(500),
    authors_json JSONB,
    publication_year INTEGER,
    venue TEXT,
    abstract_text TEXT,
    metadata_snapshot JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (project_id, id),
    CHECK ((provider IS NULL) = (normalized_provider_id IS NULL))
);
CREATE UNIQUE INDEX uq_papers_project_doi ON papers (project_id, normalized_doi)
    WHERE normalized_doi IS NOT NULL;
CREATE UNIQUE INDEX uq_papers_project_arxiv ON papers (project_id, normalized_arxiv_id)
    WHERE normalized_arxiv_id IS NOT NULL;
CREATE UNIQUE INDEX uq_papers_project_provider ON papers (project_id, provider, normalized_provider_id)
    WHERE normalized_provider_id IS NOT NULL;
CREATE INDEX ix_papers_project_content_hash ON papers (project_id, content_sha256);

CREATE TABLE paper_ingestion_runs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    paper_id UUID,
    requested_by_member_id UUID NOT NULL REFERENCES project_members (id),
    method VARCHAR(32) NOT NULL CHECK (method IN ('UPLOAD_PDF', 'DOI', 'ARXIV_ID', 'PAPER_URL', 'SEARCH_CANDIDATE')),
    source_reference TEXT NOT NULL CHECK (btrim(source_reference) <> ''),
    idempotency_key VARCHAR(200) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    status VARCHAR(32) NOT NULL CHECK (status IN ('CANDIDATE', 'FETCHING', 'STAGED', 'VALIDATING', 'FINALIZED', 'PARTIAL', 'FAILED', 'CANCELLED')),
    retry_count INTEGER NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    failure_code VARCHAR(120),
    validation_summary JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, paper_id) REFERENCES papers (project_id, id),
    FOREIGN KEY (project_id, requested_by_member_id) REFERENCES project_members (project_id, id),
    UNIQUE (project_id, idempotency_key)
);

CREATE TABLE paper_sources (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    paper_id UUID NOT NULL,
    ingestion_run_id UUID NOT NULL,
    method VARCHAR(32) NOT NULL CHECK (method IN ('UPLOAD_PDF', 'DOI', 'ARXIV_ID', 'PAPER_URL', 'SEARCH_CANDIDATE')),
    metadata_source TEXT NOT NULL CHECK (btrim(metadata_source) <> ''),
    full_text_source TEXT NOT NULL CHECK (btrim(full_text_source) <> ''),
    original_reference TEXT NOT NULL CHECK (btrim(original_reference) <> ''),
    retrieved_at TIMESTAMPTZ NOT NULL,
    source_version TEXT,
    staging_object_key TEXT,
    final_object_key TEXT NOT NULL CHECK (btrim(final_object_key) <> ''),
    mime_type VARCHAR(120) NOT NULL CHECK (btrim(mime_type) <> ''),
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    sha256 CHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    access_level VARCHAR(32) NOT NULL CHECK (access_level IN ('METADATA_ONLY', 'PREVIEW_ONLY', 'DOWNLOAD_ALLOWED')),
    rights_basis TEXT NOT NULL CHECK (btrim(rights_basis) <> ''),
    license_id TEXT,
    license_url TEXT,
    provider_policy_version TEXT,
    terms_checked_at TIMESTAMPTZ NOT NULL,
    uploader_attestation_ref TEXT,
    validation_summary JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (project_id, paper_id) REFERENCES papers (project_id, id),
    FOREIGN KEY (project_id, ingestion_run_id) REFERENCES paper_ingestion_runs (project_id, id),
    UNIQUE (project_id, id),
    UNIQUE (project_id, paper_id, id),
    UNIQUE (ingestion_run_id),
    CHECK (method <> 'UPLOAD_PDF' OR uploader_attestation_ref IS NOT NULL)
);
CREATE INDEX ix_paper_sources_paper ON paper_sources (project_id, paper_id);

CREATE OR REPLACE FUNCTION reject_paper_source_mutation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'paper source provenance is immutable' USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER trg_paper_sources_immutable
    BEFORE UPDATE OR DELETE ON paper_sources
    FOR EACH ROW EXECUTE FUNCTION reject_paper_source_mutation();

CREATE TABLE project_papers (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    paper_id UUID NOT NULL,
    source_id UUID NOT NULL,
    selected_by_member_id UUID NOT NULL REFERENCES project_members (id),
    linked BOOLEAN NOT NULL DEFAULT TRUE,
    status VARCHAR(32) NOT NULL CHECK (status IN ('READY', 'PARTIAL', 'FAILED')),
    warning_summary JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    unlinked_at TIMESTAMPTZ,
    FOREIGN KEY (project_id, paper_id) REFERENCES papers (project_id, id),
    FOREIGN KEY (project_id, paper_id, source_id) REFERENCES paper_sources (project_id, paper_id, id),
    FOREIGN KEY (project_id, selected_by_member_id) REFERENCES project_members (project_id, id),
    CHECK ((linked AND unlinked_at IS NULL) OR (NOT linked AND unlinked_at IS NOT NULL))
);
CREATE UNIQUE INDEX uq_project_papers_active ON project_papers (project_id, paper_id) WHERE linked;
CREATE INDEX ix_project_papers_project ON project_papers (project_id, linked, created_at);
