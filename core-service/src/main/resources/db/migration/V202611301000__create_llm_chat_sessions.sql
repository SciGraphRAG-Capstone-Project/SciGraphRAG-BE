CREATE TABLE llm_chat_sessions (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    build_id UUID NOT NULL,
    created_by_member_id UUID NOT NULL,
    title VARCHAR(300) NOT NULL CHECK (btrim(title) <> ''),
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    forked_from_session_id UUID REFERENCES llm_chat_sessions (id),
    busy BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (project_id, id),
    FOREIGN KEY (project_id, build_id) REFERENCES graph_builds (project_id, id),
    FOREIGN KEY (project_id, created_by_member_id) REFERENCES project_members (project_id, id)
);

CREATE INDEX ix_llm_chat_sessions_member_updated
    ON llm_chat_sessions (project_id, created_by_member_id, updated_at DESC);

CREATE TABLE llm_chat_messages (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES llm_chat_sessions (id),
    sequence_number INTEGER NOT NULL CHECK (sequence_number > 0),
    role VARCHAR(16) NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    content TEXT NOT NULL CHECK (btrim(content) <> ''),
    research_result_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (session_id, sequence_number),
    FOREIGN KEY (research_result_id) REFERENCES research_result_snapshots (id),
    CHECK ((role = 'USER' AND research_result_id IS NULL)
        OR (role = 'ASSISTANT' AND research_result_id IS NOT NULL))
);

CREATE INDEX ix_llm_chat_messages_session_sequence
    ON llm_chat_messages (session_id, sequence_number);
