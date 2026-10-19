CREATE TABLE users (
    id UUID PRIMARY KEY,
    normalized_email VARCHAR(320) NOT NULL UNIQUE,
    display_name VARCHAR(200) NOT NULL,
    system_role VARCHAR(32) NOT NULL CHECK (system_role IN ('RESEARCHER', 'ADMIN')),
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'LOCKED', 'DISABLED')),
    token_version INTEGER NOT NULL DEFAULT 0 CHECK (token_version >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_users_status_role ON users (status, system_role);

CREATE TABLE auth_identities (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    provider VARCHAR(32) NOT NULL CHECK (provider IN ('LOCAL', 'GOOGLE')),
    provider_subject VARCHAR(320) NOT NULL,
    password_hash VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_auth_identities_provider_subject UNIQUE (provider, provider_subject),
    CONSTRAINT ck_auth_identities_password_provider CHECK (
        (provider = 'LOCAL' AND password_hash IS NOT NULL)
        OR (provider <> 'LOCAL' AND password_hash IS NULL)
    )
);

CREATE INDEX ix_auth_identities_user_id ON auth_identities (user_id);

CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    refresh_token_hash VARCHAR(128) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    device_info VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_auth_sessions_expiry CHECK (expires_at > created_at)
);

CREATE INDEX ix_auth_sessions_user_expiry ON auth_sessions (user_id, expires_at);

CREATE TABLE email_verification_otps (
    id UUID PRIMARY KEY,
    normalized_email VARCHAR(320) NOT NULL,
    purpose VARCHAR(32) NOT NULL CHECK (purpose IN ('REGISTRATION', 'LOGIN', 'EMAIL_CHANGE')),
    otp_hash VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'VERIFIED', 'EXPIRED', 'LOCKED')),
    expires_at TIMESTAMPTZ NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts INTEGER NOT NULL CHECK (max_attempts > 0),
    created_at TIMESTAMPTZ NOT NULL,
    verified_at TIMESTAMPTZ,
    CONSTRAINT ck_email_verification_otps_expiry CHECK (expires_at > created_at)
);

CREATE INDEX ix_email_verification_otps_lookup
    ON email_verification_otps (normalized_email, purpose, status, expires_at);

CREATE TABLE research_domains (
    id UUID PRIMARY KEY,
    parent_id UUID REFERENCES research_domains (id),
    code VARCHAR(100) NOT NULL UNIQUE,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    display_order INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_research_domains_not_self_parent CHECK (parent_id IS NULL OR parent_id <> id)
);

CREATE INDEX ix_research_domains_parent_status ON research_domains (parent_id, status);

CREATE TABLE projects (
    id UUID PRIMARY KEY,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    active_topic_profile_id UUID,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    created_by_user_id UUID NOT NULL REFERENCES users (id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE project_topic_profiles (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    research_domain_id UUID NOT NULL REFERENCES research_domains (id),
    domain_path_snapshot_json JSONB NOT NULL,
    topic_name VARCHAR(300) NOT NULL,
    scope_description TEXT NOT NULL,
    inclusion_criteria TEXT NOT NULL,
    exclusion_criteria TEXT NOT NULL,
    keywords_json JSONB NOT NULL,
    content_hash VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'SUPERSEDED')),
    authored_by_member_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    superseded_at TIMESTAMPTZ,
    CONSTRAINT uq_project_topic_profiles_project_version UNIQUE (project_id, version_number)
);

ALTER TABLE projects
    ADD CONSTRAINT fk_projects_active_topic_profile
    FOREIGN KEY (active_topic_profile_id) REFERENCES project_topic_profiles (id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE INDEX ix_project_topic_profiles_project_status
    ON project_topic_profiles (project_id, status);

CREATE TABLE project_invitations (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    invitee_user_id UUID NOT NULL REFERENCES users (id),
    inviter_member_id UUID,
    invitee_email_snapshot VARCHAR(320) NOT NULL,
    role VARCHAR(32) NOT NULL CHECK (role IN ('RESEARCHER', 'CURATOR')),
    permission_override_json JSONB,
    invitation_token_hash VARCHAR(128) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'WITHDRAWN')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    CONSTRAINT ck_project_invitations_expiry CHECK (expires_at > created_at)
);

CREATE INDEX ix_project_invitations_token_status_expiry
    ON project_invitations (invitation_token_hash, status, expires_at);
CREATE UNIQUE INDEX uq_project_invitations_pending_user
    ON project_invitations (project_id, invitee_user_id)
    WHERE status = 'PENDING';

CREATE TABLE project_members (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    user_id UUID NOT NULL REFERENCES users (id),
    role VARCHAR(32) NOT NULL CHECK (role IN ('OWNER', 'RESEARCHER', 'CURATOR')),
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'REMOVED')),
    invitation_id UUID REFERENCES project_invitations (id),
    joined_at TIMESTAMPTZ NOT NULL,
    removed_at TIMESTAMPTZ,
    CONSTRAINT uq_project_members_project_user UNIQUE (project_id, user_id)
);

ALTER TABLE project_invitations
    ADD CONSTRAINT fk_project_invitations_inviter
    FOREIGN KEY (inviter_member_id) REFERENCES project_members (id);

ALTER TABLE project_topic_profiles
    ADD CONSTRAINT fk_project_topic_profiles_author
    FOREIGN KEY (authored_by_member_id) REFERENCES project_members (id);

CREATE UNIQUE INDEX uq_project_members_active_owner
    ON project_members (project_id)
    WHERE role = 'OWNER' AND status = 'ACTIVE';
CREATE INDEX ix_project_members_user_status ON project_members (user_id, status);
CREATE INDEX ix_project_members_project_role_status ON project_members (project_id, role, status);

CREATE TABLE permissions (
    id UUID PRIMARY KEY,
    code VARCHAR(120) NOT NULL UNIQUE,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    resource_scope VARCHAR(80) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE project_role_permissions (
    role VARCHAR(32) NOT NULL CHECK (role IN ('OWNER', 'RESEARCHER', 'CURATOR')),
    permission_id UUID NOT NULL REFERENCES permissions (id),
    effect VARCHAR(16) NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (role, permission_id)
);

CREATE TABLE project_member_permission_overrides (
    project_member_id UUID NOT NULL REFERENCES project_members (id),
    permission_id UUID NOT NULL REFERENCES permissions (id),
    effect VARCHAR(16) NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
    reason VARCHAR(1000) NOT NULL,
    granted_by_member_id UUID NOT NULL REFERENCES project_members (id),
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (project_member_id, permission_id),
    CONSTRAINT ck_permission_override_not_self_grant CHECK (project_member_id <> granted_by_member_id)
);

CREATE TABLE corpora (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    normalized_name VARCHAR(200) NOT NULL,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    created_by_member_id UUID NOT NULL REFERENCES project_members (id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uq_corpora_project_active_name
    ON corpora (project_id, normalized_name)
    WHERE status <> 'ARCHIVED';

CREATE TABLE papers (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    source VARCHAR(64) NOT NULL,
    external_identifier VARCHAR(500),
    doi VARCHAR(500),
    arxiv_identifier VARCHAR(200),
    title TEXT NOT NULL,
    abstract_text TEXT,
    metadata_json JSONB,
    source_object_key VARCHAR(1000),
    source_checksum VARCHAR(128),
    source_content_type VARCHAR(120),
    source_size_bytes BIGINT CHECK (source_size_bytes IS NULL OR source_size_bytes >= 0),
    created_by_member_id UUID NOT NULL REFERENCES project_members (id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uq_papers_project_doi
    ON papers (project_id, lower(doi)) WHERE doi IS NOT NULL;
CREATE UNIQUE INDEX uq_papers_project_arxiv
    ON papers (project_id, lower(arxiv_identifier)) WHERE arxiv_identifier IS NOT NULL;
CREATE UNIQUE INDEX uq_papers_project_external
    ON papers (project_id, source, external_identifier) WHERE external_identifier IS NOT NULL;
CREATE UNIQUE INDEX uq_papers_project_checksum
    ON papers (project_id, source_checksum) WHERE source_checksum IS NOT NULL;

CREATE TABLE corpus_papers (
    id UUID PRIMARY KEY,
    corpus_id UUID NOT NULL REFERENCES corpora (id),
    paper_id UUID NOT NULL REFERENCES papers (id),
    captured_topic_profile_id UUID NOT NULL REFERENCES project_topic_profiles (id),
    status VARCHAR(32) NOT NULL CHECK (status IN ('CANDIDATE', 'VALIDATING', 'RELEVANT', 'WARNING_PENDING_DECISION', 'VALIDATION_FAILED', 'INCLUDED', 'EXCLUDED')),
    added_by_member_id UUID NOT NULL REFERENCES project_members (id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_corpus_papers_corpus_paper UNIQUE (corpus_id, paper_id)
);

CREATE INDEX ix_corpus_papers_status_profile ON corpus_papers (status, captured_topic_profile_id);
CREATE INDEX ix_corpus_papers_paper_id ON corpus_papers (paper_id);

CREATE TABLE ai_jobs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    requested_by_member_id UUID NOT NULL REFERENCES project_members (id),
    job_type VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id UUID NOT NULL,
    correlation_id UUID NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('CREATED', 'RESERVED', 'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'RECONCILIATION_REQUIRED')),
    failure_code VARCHAR(120),
    failure_message VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_ai_jobs_project_idempotency UNIQUE (project_id, idempotency_key)
);

CREATE INDEX ix_ai_jobs_project_status ON ai_jobs (project_id, status);

CREATE TABLE paper_validation_runs (
    id UUID PRIMARY KEY,
    corpus_paper_id UUID NOT NULL REFERENCES corpus_papers (id),
    paper_id UUID NOT NULL REFERENCES papers (id),
    topic_profile_id UUID NOT NULL REFERENCES project_topic_profiles (id),
    ai_job_id UUID REFERENCES ai_jobs (id),
    execution_number INTEGER NOT NULL CHECK (execution_number > 0),
    configuration_id VARCHAR(200) NOT NULL,
    input_hash VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    result VARCHAR(32) CHECK (result IS NULL OR result IN ('RELEVANT', 'WARNING', 'INSUFFICIENT')),
    confidence NUMERIC(6, 5) CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
    explanation TEXT,
    model_name VARCHAR(200),
    model_version VARCHAR(200),
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_paper_validation_execution UNIQUE (corpus_paper_id, topic_profile_id, execution_number)
);

CREATE INDEX ix_paper_validation_status_result ON paper_validation_runs (status, result);

CREATE TABLE paper_inclusion_decisions (
    id UUID PRIMARY KEY,
    corpus_paper_id UUID NOT NULL REFERENCES corpus_papers (id),
    validation_run_id UUID REFERENCES paper_validation_runs (id),
    decision_type VARCHAR(32) NOT NULL CHECK (decision_type IN ('AUTO_INCLUDE', 'CONFIRMED_EXCLUSION', 'AUTHORIZED_OVERRIDE')),
    outcome VARCHAR(32) NOT NULL CHECK (outcome IN ('INCLUDED', 'EXCLUDED')),
    actor_member_id UUID REFERENCES project_members (id),
    reason VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_paper_inclusion_override_reason CHECK (
        decision_type <> 'AUTHORIZED_OVERRIDE' OR (actor_member_id IS NOT NULL AND reason IS NOT NULL)
    )
);

CREATE INDEX ix_paper_inclusion_decisions_corpus_paper ON paper_inclusion_decisions (corpus_paper_id, created_at);

CREATE TABLE paper_processing_versions (
    id UUID PRIMARY KEY,
    paper_id UUID NOT NULL REFERENCES papers (id),
    inclusion_decision_id UUID REFERENCES paper_inclusion_decisions (id),
    ai_job_id UUID REFERENCES ai_jobs (id),
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    configuration_id VARCHAR(200) NOT NULL,
    input_checksum VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'PROCESSING', 'READY', 'NEEDS_REVIEW', 'FAILED', 'ARCHIVED')),
    parsed_object_key VARCHAR(1000),
    parsed_checksum VARCHAR(128),
    quality_score NUMERIC(6, 5) CHECK (quality_score IS NULL OR (quality_score >= 0 AND quality_score <= 1)),
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_paper_processing_version UNIQUE (paper_id, version_number),
    CONSTRAINT ck_paper_processing_ready_artifact CHECK (
        status <> 'READY' OR (parsed_object_key IS NOT NULL AND parsed_checksum IS NOT NULL)
    )
);

CREATE INDEX ix_paper_processing_status_config ON paper_processing_versions (status, configuration_id, input_checksum);

CREATE TABLE corpus_snapshots (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    corpus_id UUID NOT NULL REFERENCES corpora (id),
    topic_profile_id UUID NOT NULL REFERENCES project_topic_profiles (id),
    snapshot_number INTEGER NOT NULL CHECK (snapshot_number > 0),
    content_hash VARCHAR(128) NOT NULL,
    created_by_member_id UUID NOT NULL REFERENCES project_members (id),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_corpus_snapshots_corpus_number UNIQUE (corpus_id, snapshot_number)
);

CREATE TABLE corpus_snapshot_papers (
    corpus_snapshot_id UUID NOT NULL REFERENCES corpus_snapshots (id),
    corpus_paper_id UUID NOT NULL REFERENCES corpus_papers (id),
    paper_id UUID NOT NULL REFERENCES papers (id),
    inclusion_decision_id UUID NOT NULL REFERENCES paper_inclusion_decisions (id),
    processing_version_id UUID NOT NULL REFERENCES paper_processing_versions (id),
    ordinal INTEGER NOT NULL CHECK (ordinal >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (corpus_snapshot_id, corpus_paper_id),
    CONSTRAINT uq_corpus_snapshot_papers_ordinal UNIQUE (corpus_snapshot_id, ordinal)
);

CREATE TABLE graph_builds (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    corpus_snapshot_id UUID NOT NULL REFERENCES corpus_snapshots (id),
    topic_profile_id UUID NOT NULL REFERENCES project_topic_profiles (id),
    ai_job_id UUID NOT NULL REFERENCES ai_jobs (id),
    build_number INTEGER NOT NULL CHECK (build_number > 0),
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    configuration_id VARCHAR(200) NOT NULL,
    manifest_object_key VARCHAR(1000),
    manifest_hash VARCHAR(128),
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'QUALITY_CHECK', 'READY', 'FAILED', 'CANCELLED')),
    quality_report_json JSONB,
    active BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    activated_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_graph_builds_project_number UNIQUE (project_id, build_number),
    CONSTRAINT ck_graph_builds_ready_manifest CHECK (
        status <> 'READY' OR (manifest_object_key IS NOT NULL AND manifest_hash IS NOT NULL)
    ),
    CONSTRAINT ck_graph_builds_active_ready CHECK (NOT active OR status = 'READY')
);

CREATE UNIQUE INDEX uq_graph_builds_active_project ON graph_builds (project_id) WHERE active;
CREATE INDEX ix_graph_builds_project_status ON graph_builds (project_id, status);

CREATE TABLE graph_exports (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    graph_build_id UUID NOT NULL REFERENCES graph_builds (id),
    requested_by_member_id UUID NOT NULL REFERENCES project_members (id),
    scope_json JSONB NOT NULL,
    format VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('REQUESTED', 'PROCESSING', 'READY', 'FAILED', 'EXPIRED')),
    object_key VARCHAR(1000),
    checksum VARCHAR(128),
    expires_at TIMESTAMPTZ,
    reuse_key VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT ck_graph_exports_ready_artifact CHECK (
        status <> 'READY' OR (object_key IS NOT NULL AND checksum IS NOT NULL)
    )
);

CREATE INDEX ix_graph_exports_project_build_status_expiry ON graph_exports (project_id, graph_build_id, status, expires_at);
CREATE UNIQUE INDEX uq_graph_exports_reuse_key ON graph_exports (project_id, reuse_key);

CREATE TABLE review_tasks (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects (id),
    graph_build_id UUID REFERENCES graph_builds (id),
    target_type VARCHAR(64) NOT NULL,
    target_id UUID NOT NULL,
    assertion_id UUID,
    assigned_to_member_id UUID REFERENCES project_members (id),
    state VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'IN_REVIEW', 'APPLYING', 'RESOLVED', 'APPLY_FAILED', 'NEEDS_MORE_EVIDENCE', 'CANCELLED')),
    priority INTEGER NOT NULL DEFAULT 0,
    reason VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL,
    claimed_at TIMESTAMPTZ,
    resolved_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX uq_review_tasks_open_equivalent
    ON review_tasks (project_id, target_type, target_id, COALESCE(assertion_id, '00000000-0000-0000-0000-000000000000'::uuid))
    WHERE state IN ('OPEN', 'IN_REVIEW', 'APPLYING');
CREATE INDEX ix_review_tasks_assignee_state_build ON review_tasks (assigned_to_member_id, state, graph_build_id);

CREATE TABLE curation_actions (
    id UUID PRIMARY KEY,
    review_task_id UUID NOT NULL REFERENCES review_tasks (id),
    actor_member_id UUID NOT NULL REFERENCES project_members (id),
    action VARCHAR(64) NOT NULL,
    before_value_json JSONB,
    proposed_value_json JSONB NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL CHECK (status IN ('RECORDED', 'APPLYING', 'APPLIED', 'FAILED')),
    effect_build_id UUID REFERENCES graph_builds (id),
    created_at TIMESTAMPTZ NOT NULL,
    applied_at TIMESTAMPTZ
);

CREATE TABLE audit_events (
    id UUID PRIMARY KEY,
    actor_user_id UUID REFERENCES users (id),
    actor_member_id UUID REFERENCES project_members (id),
    project_id UUID REFERENCES projects (id),
    action VARCHAR(120) NOT NULL,
    target_type VARCHAR(80),
    target_id UUID,
    correlation_id UUID,
    reason VARCHAR(2000),
    metadata_json JSONB,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_audit_events_project_created ON audit_events (project_id, created_at);
CREATE INDEX ix_audit_events_correlation ON audit_events (correlation_id);

CREATE TABLE entitlement_features (
    id UUID PRIMARY KEY,
    code VARCHAR(120) NOT NULL UNIQUE,
    name VARCHAR(200) NOT NULL,
    description TEXT,
    metered BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE plans (
    id UUID PRIMARY KEY,
    code VARCHAR(120) NOT NULL,
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    name VARCHAR(200) NOT NULL,
    billing_period VARCHAR(32) NOT NULL,
    price_amount NUMERIC(19, 4) NOT NULL CHECK (price_amount >= 0),
    currency CHAR(3) NOT NULL,
    included_credits NUMERIC(19, 4) NOT NULL CHECK (included_credits >= 0),
    status VARCHAR(32) NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'RETIRED')),
    effective_from TIMESTAMPTZ NOT NULL,
    effective_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_plans_code_version UNIQUE (code, version_number),
    CONSTRAINT ck_plans_effective_window CHECK (effective_until IS NULL OR effective_until > effective_from)
);

CREATE TABLE plan_features (
    plan_id UUID NOT NULL REFERENCES plans (id),
    feature_id UUID NOT NULL REFERENCES entitlement_features (id),
    enabled BOOLEAN NOT NULL,
    quota NUMERIC(19, 4),
    unit_cost NUMERIC(19, 4),
    cost_rule_json JSONB,
    PRIMARY KEY (plan_id, feature_id),
    CONSTRAINT ck_plan_features_quota CHECK (quota IS NULL OR quota >= 0),
    CONSTRAINT ck_plan_features_unit_cost CHECK (unit_cost IS NULL OR unit_cost >= 0)
);

CREATE TABLE subscriptions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    plan_id UUID NOT NULL REFERENCES plans (id),
    status VARCHAR(32) NOT NULL CHECK (status IN ('TRIAL', 'ACTIVE', 'PAST_DUE', 'CANCEL_AT_PERIOD_END', 'CANCELLED', 'EXPIRED')),
    period_start TIMESTAMPTZ NOT NULL,
    period_end TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ,
    scheduled_plan_id UUID REFERENCES plans (id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_subscriptions_period CHECK (period_end > period_start)
);

CREATE UNIQUE INDEX uq_subscriptions_current_user
    ON subscriptions (user_id)
    WHERE status IN ('TRIAL', 'ACTIVE', 'PAST_DUE', 'CANCEL_AT_PERIOD_END');

CREATE TABLE payment_transactions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    subscription_id UUID REFERENCES subscriptions (id),
    provider VARCHAR(64) NOT NULL,
    provider_order_code VARCHAR(200) NOT NULL UNIQUE,
    provider_reference VARCHAR(300),
    amount NUMERIC(19, 4) NOT NULL CHECK (amount >= 0),
    currency CHAR(3) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED', 'RECONCILIATION_REQUIRED')),
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    failure_code VARCHAR(120),
    failure_message VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX uq_payment_provider_reference
    ON payment_transactions (provider, provider_reference)
    WHERE provider_reference IS NOT NULL;

CREATE TABLE webhook_events (
    id UUID PRIMARY KEY,
    provider VARCHAR(64) NOT NULL,
    provider_event_id VARCHAR(300) NOT NULL,
    payload_hash VARCHAR(128) NOT NULL,
    signature VARCHAR(1000) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('RECEIVED', 'PROCESSED', 'REJECTED', 'RECONCILIATION_REQUIRED')),
    received_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    error_message VARCHAR(1000),
    CONSTRAINT uq_webhook_provider_event UNIQUE (provider, provider_event_id)
);

CREATE TABLE credit_wallets (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id) UNIQUE,
    available_balance NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (available_balance >= 0),
    reserved_balance NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (reserved_balance >= 0),
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE credit_ledger (
    id UUID PRIMARY KEY,
    wallet_id UUID NOT NULL REFERENCES credit_wallets (id),
    entry_type VARCHAR(32) NOT NULL CHECK (entry_type IN ('GRANT', 'RESERVE', 'SETTLE', 'RELEASE', 'CORRECTION')),
    amount NUMERIC(19, 4) NOT NULL CHECK (amount <> 0),
    available_after NUMERIC(19, 4) NOT NULL CHECK (available_after >= 0),
    reserved_after NUMERIC(19, 4) NOT NULL CHECK (reserved_after >= 0),
    reference_type VARCHAR(64),
    reference_id UUID,
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_credit_ledger_wallet_created ON credit_ledger (wallet_id, created_at);

CREATE TABLE usage_events (
    id UUID PRIMARY KEY,
    ai_job_id UUID NOT NULL REFERENCES ai_jobs (id) UNIQUE,
    project_id UUID NOT NULL REFERENCES projects (id),
    funding_owner_user_id UUID NOT NULL REFERENCES users (id),
    initiated_by_member_id UUID NOT NULL REFERENCES project_members (id),
    wallet_id UUID NOT NULL REFERENCES credit_wallets (id),
    entitlement_feature_id UUID NOT NULL REFERENCES entitlement_features (id),
    estimated_amount NUMERIC(19, 4) NOT NULL CHECK (estimated_amount >= 0),
    actual_amount NUMERIC(19, 4) CHECK (actual_amount IS NULL OR actual_amount >= 0),
    status VARCHAR(32) NOT NULL CHECK (status IN ('ESTIMATED', 'RESERVED', 'CONSUMED', 'RELEASED', 'RECONCILIATION_REQUIRED')),
    reservation_ledger_id UUID REFERENCES credit_ledger (id),
    settlement_ledger_id UUID REFERENCES credit_ledger (id),
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ
);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(120) NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    payload_json JSONB NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'RETRYING', 'DEAD')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_retry_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX ix_outbox_events_status_retry ON outbox_events (status, next_retry_at, created_at);

CREATE TABLE inbox_events (
    message_id UUID PRIMARY KEY,
    message_type VARCHAR(120) NOT NULL,
    producer VARCHAR(120) NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    payload_hash VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'RETRYING', 'DEAD')),
    received_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    error_message VARCHAR(1000)
);

CREATE INDEX ix_inbox_events_status_received ON inbox_events (status, received_at);

CREATE OR REPLACE FUNCTION prevent_immutable_row_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'immutable record cannot be modified: %', TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER trg_paper_inclusion_decisions_immutable
    BEFORE UPDATE OR DELETE ON paper_inclusion_decisions
    FOR EACH ROW EXECUTE FUNCTION prevent_immutable_row_mutation();
CREATE TRIGGER trg_corpus_snapshots_immutable
    BEFORE UPDATE OR DELETE ON corpus_snapshots
    FOR EACH ROW EXECUTE FUNCTION prevent_immutable_row_mutation();
CREATE TRIGGER trg_corpus_snapshot_papers_immutable
    BEFORE UPDATE OR DELETE ON corpus_snapshot_papers
    FOR EACH ROW EXECUTE FUNCTION prevent_immutable_row_mutation();
CREATE TRIGGER trg_audit_events_immutable
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION prevent_immutable_row_mutation();
CREATE TRIGGER trg_credit_ledger_immutable
    BEFORE UPDATE OR DELETE ON credit_ledger
    FOR EACH ROW EXECUTE FUNCTION prevent_immutable_row_mutation();
