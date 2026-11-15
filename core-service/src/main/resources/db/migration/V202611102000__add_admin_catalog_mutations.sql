ALTER TABLE research_domains
    DROP CONSTRAINT IF EXISTS research_domains_status_check;

ALTER TABLE research_domains
    ADD CONSTRAINT research_domains_status_check
        CHECK (status IN ('DRAFT', 'ACTIVE', 'INACTIVE'));

ALTER TABLE research_domains
    ADD COLUMN lock_version BIGINT NOT NULL DEFAULT 0 CHECK (lock_version >= 0);

CREATE TABLE domain_ontology_releases (
    id UUID PRIMARY KEY,
    research_domain_id UUID NOT NULL REFERENCES research_domains (id),
    release_version VARCHAR(100) NOT NULL CHECK (btrim(release_version) <> ''),
    status VARCHAR(32) NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    lock_version BIGINT NOT NULL DEFAULT 0 CHECK (lock_version >= 0),
    CONSTRAINT uq_domain_ontology_release UNIQUE (research_domain_id, release_version),
    CONSTRAINT ck_domain_ontology_release_published_at CHECK (
        (status = 'PUBLISHED' AND published_at IS NOT NULL)
        OR (status <> 'PUBLISHED')
    )
);

CREATE INDEX ix_domain_ontology_release_lookup
    ON domain_ontology_releases (research_domain_id, status, release_version);

CREATE TABLE admin_idempotency_records (
    id UUID PRIMARY KEY,
    actor_user_id UUID NOT NULL REFERENCES users (id),
    operation VARCHAR(120) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    request_hash VARCHAR(128) NOT NULL,
    resource_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_admin_idempotency_actor_operation_key
        UNIQUE (actor_user_id, operation, idempotency_key)
);

CREATE INDEX ix_admin_idempotency_created_at
    ON admin_idempotency_records (created_at);

CREATE INDEX ix_audit_events_admin_read
    ON audit_events (created_at DESC, action, target_type, target_id);
