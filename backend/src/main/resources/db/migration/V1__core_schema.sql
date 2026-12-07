-- PromptLab core schema.
-- Never edit this file after it has been applied anywhere. Add a new V<n>__*.sql migration instead.

-- ---------------------------------------------------------------- identity
CREATE TABLE workspaces (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(120) NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE users (
    id             BIGSERIAL PRIMARY KEY,
    workspace_id   BIGINT       NOT NULL REFERENCES workspaces(id),
    username       VARCHAR(60)  NOT NULL UNIQUE,
    display_name   VARCHAR(120) NOT NULL,
    password_hash  VARCHAR(100) NOT NULL,
    active         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT users_username_format CHECK (username ~ '^[a-z0-9._-]{3,60}$')
);
CREATE INDEX idx_users_workspace ON users(workspace_id);

CREATE TABLE roles (
    id           SMALLSERIAL PRIMARY KEY,
    name         VARCHAR(40)  NOT NULL UNIQUE,
    description  VARCHAR(255) NOT NULL
);

CREATE TABLE user_roles (
    user_id  BIGINT   NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id  SMALLINT NOT NULL REFERENCES roles(id),
    PRIMARY KEY (user_id, role_id)
);
CREATE INDEX idx_user_roles_role ON user_roles(role_id);

CREATE TABLE projects (
    id            BIGSERIAL PRIMARY KEY,
    workspace_id  BIGINT       NOT NULL REFERENCES workspaces(id),
    name          VARCHAR(120) NOT NULL,
    description   TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (workspace_id, name)
);

CREATE TABLE project_members (
    project_id  BIGINT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    user_id     BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    PRIMARY KEY (project_id, user_id)
);
CREATE INDEX idx_project_members_user ON project_members(user_id);

CREATE TABLE workspace_settings (
    workspace_id  BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    setting_key   VARCHAR(80)  NOT NULL,
    setting_value VARCHAR(2000) NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, setting_key)
);

-- ---------------------------------------------------------------- providers, models, pricing
-- Provider metadata only. API keys are NEVER stored here: api_key_env_var names the
-- backend environment variable that holds the secret.
CREATE TABLE providers (
    code             VARCHAR(30)  PRIMARY KEY,
    display_name     VARCHAR(80)  NOT NULL,
    base_url         VARCHAR(255) NOT NULL,
    api_key_env_var  VARCHAR(80)  NOT NULL,
    enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    docs_url         VARCHAR(255)
);

CREATE TABLE models (
    id                           BIGSERIAL PRIMARY KEY,
    provider_code                VARCHAR(30)  NOT NULL REFERENCES providers(code),
    model_identifier             VARCHAR(120) NOT NULL,
    display_name                 VARCHAR(120) NOT NULL,
    supports_native_json_schema  BOOLEAN      NOT NULL DEFAULT FALSE,
    supports_json_mode           BOOLEAN      NOT NULL DEFAULT FALSE,
    context_window_tokens        INTEGER      NOT NULL CHECK (context_window_tokens > 0),
    max_output_tokens            INTEGER      NOT NULL CHECK (max_output_tokens > 0),
    enabled                      BOOLEAN      NOT NULL DEFAULT TRUE,
    notes                        TEXT,
    created_at                   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (provider_code, model_identifier)
);

-- Immutable pricing versions. A new price = a new row with version+1; old rows are kept
-- so historical cost_records stay reproducible. Prices are USD per 1M tokens.
CREATE TABLE model_pricing (
    id                              BIGSERIAL PRIMARY KEY,
    model_id                        BIGINT        NOT NULL REFERENCES models(id),
    version                         INTEGER       NOT NULL CHECK (version > 0),
    input_price_per_mtok            NUMERIC(14,6) NOT NULL CHECK (input_price_per_mtok >= 0),
    output_price_per_mtok           NUMERIC(14,6) NOT NULL CHECK (output_price_per_mtok >= 0),
    cached_input_price_per_mtok     NUMERIC(14,6) CHECK (cached_input_price_per_mtok >= 0),
    long_context_threshold_tokens   INTEGER       CHECK (long_context_threshold_tokens > 0),
    long_input_price_per_mtok       NUMERIC(14,6),
    long_output_price_per_mtok      NUMERIC(14,6),
    currency                        CHAR(3)       NOT NULL DEFAULT 'USD',
    source_url                      VARCHAR(400),
    verified_on                     DATE,
    notes                           TEXT,
    active                          BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at                      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    UNIQUE (model_id, version),
    CONSTRAINT pricing_long_ctx_complete CHECK (
        (long_context_threshold_tokens IS NULL AND long_input_price_per_mtok IS NULL AND long_output_price_per_mtok IS NULL)
        OR (long_context_threshold_tokens IS NOT NULL AND long_input_price_per_mtok IS NOT NULL AND long_output_price_per_mtok IS NOT NULL))
);
-- at most one active price per model
CREATE UNIQUE INDEX uq_model_pricing_active ON model_pricing(model_id) WHERE active;

-- ---------------------------------------------------------------- prompts
CREATE TABLE prompts (
    id                  BIGSERIAL PRIMARY KEY,
    workspace_id        BIGINT       NOT NULL REFERENCES workspaces(id),
    owner_id            BIGINT       NOT NULL REFERENCES users(id),
    name                VARCHAR(160) NOT NULL,
    description         TEXT,
    status              VARCHAR(20)  NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','APPROVED','ARCHIVED')),
    current_version_id  BIGINT,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (workspace_id, name)
);
CREATE INDEX idx_prompts_owner ON prompts(owner_id);
CREATE INDEX idx_prompts_status ON prompts(status);

-- Immutable: rows are never updated. Editing content creates version_number+1.
CREATE TABLE prompt_versions (
    id                   BIGSERIAL PRIMARY KEY,
    prompt_id            BIGINT      NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
    version_number       INTEGER     NOT NULL CHECK (version_number > 0),
    system_instructions  TEXT        NOT NULL DEFAULT '',
    user_template        TEXT        NOT NULL,
    variables            JSONB       NOT NULL DEFAULT '[]'::jsonb,
    output_format        VARCHAR(10) NOT NULL DEFAULT 'TEXT' CHECK (output_format IN ('TEXT','JSON')),
    output_schema        JSON,  -- json (not jsonb) keeps the author's key order
    change_note          VARCHAR(400),
    created_by           BIGINT      NOT NULL REFERENCES users(id),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (prompt_id, version_number)
);

ALTER TABLE prompts ADD CONSTRAINT fk_prompts_current_version
    FOREIGN KEY (current_version_id) REFERENCES prompt_versions(id) DEFERRABLE INITIALLY DEFERRED;

-- Users (typically PROMPT_WRITER) explicitly allowed to edit a prompt they do not own.
CREATE TABLE prompt_editors (
    prompt_id   BIGINT NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
    user_id     BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    granted_by  BIGINT NOT NULL REFERENCES users(id),
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (prompt_id, user_id)
);

-- ---------------------------------------------------------------- experiments
-- Experiment rows are snapshots: they copy the resolved prompt and schema so history is
-- reproducible even if the prompt is edited later. prompt_version_id records the exact version.
CREATE TABLE experiments (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT       NOT NULL REFERENCES users(id),
    prompt_id           BIGINT       REFERENCES prompts(id),
    prompt_version_id   BIGINT       REFERENCES prompt_versions(id),
    title               VARCHAR(200) NOT NULL,
    system_snapshot     TEXT         NOT NULL DEFAULT '',
    template_snapshot   TEXT         NOT NULL,
    resolved_prompt     TEXT         NOT NULL,
    variable_values     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    output_format       VARCHAR(10)  NOT NULL CHECK (output_format IN ('TEXT','JSON')),
    output_schema       JSON,
    execution_mode      VARCHAR(10)  NOT NULL CHECK (execution_mode IN ('DEMO','LIVE')),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT experiments_version_needs_prompt CHECK (prompt_version_id IS NULL OR prompt_id IS NOT NULL)
);
CREATE INDEX idx_experiments_user_created ON experiments(user_id, created_at DESC);
CREATE INDEX idx_experiments_prompt ON experiments(prompt_id);
CREATE INDEX idx_experiments_created ON experiments(created_at DESC);

CREATE TABLE execution_runs (
    id                        BIGSERIAL PRIMARY KEY,
    experiment_id             BIGINT       NOT NULL REFERENCES experiments(id) ON DELETE CASCADE,
    model_id                  BIGINT       NOT NULL REFERENCES models(id),
    provider_code             VARCHAR(30)  NOT NULL,
    model_identifier          VARCHAR(120) NOT NULL,
    attempt                   INTEGER      NOT NULL DEFAULT 1 CHECK (attempt > 0),
    retry_of_run_id           BIGINT       REFERENCES execution_runs(id),
    superseded                BOOLEAN      NOT NULL DEFAULT FALSE,
    status                    VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING','RUNNING','SUCCEEDED','FAILED','TIMEOUT')),
    is_demo                   BOOLEAN      NOT NULL,
    response_text             TEXT,
    error_type                VARCHAR(40),
    error_message             TEXT,
    latency_ms                INTEGER,
    structured_output_mode    VARCHAR(20)  CHECK (structured_output_mode IN ('NATIVE_SCHEMA','JSON_MODE','PROMPT_ONLY','NONE')),
    json_parse_status         VARCHAR(20)  NOT NULL DEFAULT 'NOT_APPLICABLE' CHECK (json_parse_status IN ('NOT_APPLICABLE','VALID','INVALID')),
    json_parse_error          TEXT,
    json_extracted_from_fence BOOLEAN      NOT NULL DEFAULT FALSE,
    schema_validation_status  VARCHAR(20)  NOT NULL DEFAULT 'NOT_APPLICABLE' CHECK (schema_validation_status IN ('NOT_APPLICABLE','VALID','INVALID','SKIPPED')),
    schema_errors             JSONB,
    provider_metadata         JSONB,
    started_at                TIMESTAMPTZ,
    completed_at              TIMESTAMPTZ,
    created_at                TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_runs_experiment ON execution_runs(experiment_id);
CREATE INDEX idx_runs_model ON execution_runs(model_id);
CREATE INDEX idx_runs_status ON execution_runs(status);

-- ---------------------------------------------------------------- shared context
CREATE TABLE conversation_threads (
    id                  BIGSERIAL PRIMARY KEY,
    owner_id            BIGINT       NOT NULL REFERENCES users(id),
    project_id          BIGINT       REFERENCES projects(id),
    title               VARCHAR(200) NOT NULL,
    summary             TEXT         NOT NULL DEFAULT '',
    summary_updated_at  TIMESTAMPTZ,
    archived            BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_threads_owner_updated ON conversation_threads(owner_id, updated_at DESC);
CREATE INDEX idx_threads_project ON conversation_threads(project_id);

-- Messages never carry a provider identity for the thread itself; each ASSISTANT row
-- records which provider/model produced it.
CREATE TABLE conversation_messages (
    id                BIGSERIAL PRIMARY KEY,
    thread_id         BIGINT       NOT NULL REFERENCES conversation_threads(id) ON DELETE CASCADE,
    role              VARCHAR(12)  NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content           TEXT         NOT NULL,
    status            VARCHAR(12)  NOT NULL DEFAULT 'COMPLETE' CHECK (status IN ('COMPLETE','FAILED')),
    error_message     TEXT,
    model_id          BIGINT       REFERENCES models(id),
    provider_code     VARCHAR(30),
    model_identifier  VARCHAR(120),
    is_demo           BOOLEAN      NOT NULL DEFAULT FALSE,
    source            VARCHAR(12)  NOT NULL DEFAULT 'APP' CHECK (source IN ('APP','MCP')),
    external_client   VARCHAR(80),
    latency_ms        INTEGER,
    context_summary   JSONB,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    search_vector     TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
    CONSTRAINT msg_failed_is_assistant CHECK (status = 'COMPLETE' OR role = 'ASSISTANT')
);
CREATE INDEX idx_messages_thread_created ON conversation_messages(thread_id, created_at, id);
CREATE INDEX idx_messages_search ON conversation_messages USING GIN (search_vector);

CREATE TABLE memories (
    id                 BIGSERIAL PRIMARY KEY,
    workspace_id       BIGINT       NOT NULL REFERENCES workspaces(id),
    owner_id           BIGINT       NOT NULL REFERENCES users(id),
    scope              VARCHAR(12)  NOT NULL CHECK (scope IN ('USER','PROJECT','WORKSPACE','THREAD')),
    project_id         BIGINT       REFERENCES projects(id),
    thread_id          BIGINT       REFERENCES conversation_threads(id) ON DELETE CASCADE,
    category           VARCHAR(20)  NOT NULL CHECK (category IN ('PREFERENCE','PROJECT_FACT','DECISION','CONSTRAINT','OPEN_TASK','REFERENCE','NOTE')),
    content            TEXT         NOT NULL CHECK (length(content) BETWEEN 1 AND 4000),
    pinned             BOOLEAN      NOT NULL DEFAULT FALSE,
    active             BOOLEAN      NOT NULL DEFAULT TRUE,
    source             VARCHAR(20)  NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL','MESSAGE','COMMAND','MCP')),
    source_message_id  BIGINT       REFERENCES conversation_messages(id) ON DELETE SET NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    search_vector      TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
    CONSTRAINT memory_scope_target CHECK (
        (scope = 'USER'      AND project_id IS NULL     AND thread_id IS NULL) OR
        (scope = 'PROJECT'   AND project_id IS NOT NULL AND thread_id IS NULL) OR
        (scope = 'WORKSPACE' AND project_id IS NULL     AND thread_id IS NULL) OR
        (scope = 'THREAD'    AND thread_id IS NOT NULL))
);
CREATE INDEX idx_memories_owner_scope ON memories(owner_id, scope) WHERE active;
CREATE INDEX idx_memories_project ON memories(project_id) WHERE active;
CREATE INDEX idx_memories_thread ON memories(thread_id) WHERE active;
CREATE INDEX idx_memories_workspace_scope ON memories(workspace_id, scope) WHERE active;
CREATE INDEX idx_memories_search ON memories USING GIN (search_vector);

-- ---------------------------------------------------------------- usage & cost
-- One usage row per model call: either a playground execution run or a chat assistant message.
CREATE TABLE usage_records (
    id                   BIGSERIAL PRIMARY KEY,
    user_id              BIGINT      NOT NULL REFERENCES users(id),
    model_id             BIGINT      NOT NULL REFERENCES models(id),
    prompt_id            BIGINT      REFERENCES prompts(id),
    execution_run_id     BIGINT      UNIQUE REFERENCES execution_runs(id) ON DELETE CASCADE,
    message_id           BIGINT      UNIQUE REFERENCES conversation_messages(id) ON DELETE CASCADE,
    input_tokens         INTEGER     NOT NULL CHECK (input_tokens >= 0),
    output_tokens        INTEGER     NOT NULL CHECK (output_tokens >= 0),
    total_tokens         INTEGER     NOT NULL CHECK (total_tokens >= 0),
    cached_input_tokens  INTEGER     NOT NULL DEFAULT 0 CHECK (cached_input_tokens >= 0),
    reasoning_tokens     INTEGER     NOT NULL DEFAULT 0 CHECK (reasoning_tokens >= 0),
    usage_source         VARCHAR(20) NOT NULL CHECK (usage_source IN ('PROVIDER','ESTIMATED','DEMO')),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT usage_one_origin CHECK ((execution_run_id IS NULL) <> (message_id IS NULL)),
    CONSTRAINT usage_total CHECK (total_tokens = input_tokens + output_tokens)
);
CREATE INDEX idx_usage_created ON usage_records(created_at);
CREATE INDEX idx_usage_model_created ON usage_records(model_id, created_at);
CREATE INDEX idx_usage_prompt_created ON usage_records(prompt_id, created_at);

-- Cost snapshot: the exact per-token rates and pricing version used at execution time.
CREATE TABLE cost_records (
    id                     BIGSERIAL PRIMARY KEY,
    usage_record_id        BIGINT         NOT NULL UNIQUE REFERENCES usage_records(id) ON DELETE CASCADE,
    pricing_id             BIGINT         NOT NULL REFERENCES model_pricing(id),
    pricing_version        INTEGER        NOT NULL,
    input_rate_per_token   NUMERIC(20,12) NOT NULL,
    output_rate_per_token  NUMERIC(20,12) NOT NULL,
    cached_rate_per_token  NUMERIC(20,12),
    long_context_applied   BOOLEAN        NOT NULL DEFAULT FALSE,
    input_cost             NUMERIC(18,8)  NOT NULL,
    output_cost            NUMERIC(18,8)  NOT NULL,
    total_cost             NUMERIC(18,8)  NOT NULL,
    currency               CHAR(3)        NOT NULL DEFAULT 'USD',
    cost_basis             VARCHAR(20)    NOT NULL CHECK (cost_basis IN ('PROVIDER_USAGE','ESTIMATED_USAGE','DEMO')),
    created_at             TIMESTAMPTZ    NOT NULL DEFAULT now()
);
