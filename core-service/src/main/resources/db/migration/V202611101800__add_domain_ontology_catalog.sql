-- CORE-301: immutable, release-versioned Global Domain Ontology definitions.

CREATE TABLE domain_entity_types (
    id UUID PRIMARY KEY,
    research_domain_id UUID NOT NULL REFERENCES research_domains (id),
    release_version VARCHAR(100) NOT NULL CHECK (btrim(release_version) <> ''),
    code VARCHAR(100) NOT NULL CHECK (btrim(code) <> ''),
    name VARCHAR(200) NOT NULL CHECK (btrim(name) <> ''),
    description TEXT,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_domain_entity_types_release_code
        UNIQUE (research_domain_id, release_version, code)
);

CREATE INDEX ix_domain_entity_types_release
    ON domain_entity_types (research_domain_id, release_version, status, code);

CREATE TABLE domain_relation_types (
    id UUID PRIMARY KEY,
    research_domain_id UUID NOT NULL REFERENCES research_domains (id),
    release_version VARCHAR(100) NOT NULL CHECK (btrim(release_version) <> ''),
    code VARCHAR(100) NOT NULL CHECK (btrim(code) <> ''),
    name VARCHAR(200) NOT NULL CHECK (btrim(name) <> ''),
    description TEXT,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_domain_relation_types_release_code
        UNIQUE (research_domain_id, release_version, code)
);

CREATE INDEX ix_domain_relation_types_release
    ON domain_relation_types (research_domain_id, release_version, status, code);
