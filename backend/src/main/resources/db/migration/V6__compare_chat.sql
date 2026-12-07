-- Compare chat: a chatbot where every question goes to several models at once. Each model keeps its own
-- conversation history, so the answers can be compared turn by turn. There is no golden set for questions users
-- invent on the fly, so each answer is graded without a reference: by an LLM judge that compares the answers to one
-- another (reference-free) and by the user's own votes. Turns where the user picked a best answer form a golden set
-- that grows over time and can be exported to an LLM eval suite.

CREATE TABLE arena_sessions (
    id             BIGSERIAL PRIMARY KEY,
    owner_id       BIGINT       NOT NULL REFERENCES users(id),
    title          VARCHAR(200) NOT NULL DEFAULT 'New comparison',
    system_prompt  TEXT         NOT NULL DEFAULT '' CHECK (length(system_prompt) <= 20000),
    model_ids      JSONB        NOT NULL CHECK (jsonb_typeof(model_ids) = 'array'),
    judge_model_id BIGINT       REFERENCES models(id),
    -- sessions are archived, never deleted, so their usage and cost history stays on record
    archived       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_arena_sessions_owner ON arena_sessions(owner_id, updated_at DESC);

-- One question asked to every model of the session.
CREATE TABLE arena_turns (
    id                  BIGSERIAL PRIMARY KEY,
    session_id          BIGINT      NOT NULL REFERENCES arena_sessions(id) ON DELETE CASCADE,
    question            TEXT        NOT NULL CHECK (length(question) BETWEEN 1 AND 50000),
    -- the user's pick of the best answer; a turn with a pick is part of the golden set
    best_model_id       BIGINT      REFERENCES models(id),
    judge_status        VARCHAR(12) NOT NULL DEFAULT 'NONE' CHECK (judge_status IN ('NONE','DONE','FAILED')),
    judge_model_id      BIGINT      REFERENCES models(id),
    judge_best_model_id BIGINT      REFERENCES models(id),
    judge_summary       TEXT,
    judge_error         TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_arena_turns_session ON arena_turns(session_id, id);
CREATE INDEX idx_arena_turns_golden ON arena_turns(session_id) WHERE best_model_id IS NOT NULL;

-- One model's answer to one turn. A retry replaces the row's content (the usage of every attempt stays recorded).
CREATE TABLE arena_replies (
    id            BIGSERIAL PRIMARY KEY,
    turn_id       BIGINT      NOT NULL REFERENCES arena_turns(id) ON DELETE CASCADE,
    model_id      BIGINT      NOT NULL REFERENCES models(id),
    status        VARCHAR(12) NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING','COMPLETE','FAILED')),
    content       TEXT        NOT NULL DEFAULT '',
    error_message TEXT,
    latency_ms    INTEGER     CHECK (latency_ms >= 0),
    attempt       INTEGER     NOT NULL DEFAULT 1 CHECK (attempt > 0),
    -- set when a call for this reply starts, so two requests never call the model twice for the same answer
    started_at    TIMESTAMPTZ,
    is_demo       BOOLEAN     NOT NULL DEFAULT FALSE,
    judge_score   SMALLINT    CHECK (judge_score BETWEEN 1 AND 5),
    judge_reason  TEXT,
    user_rating   SMALLINT    CHECK (user_rating IN (-1, 1)),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_arena_reply UNIQUE (turn_id, model_id)
);
CREATE INDEX idx_arena_replies_model ON arena_replies(model_id);

-- Answers and judge calls are billed model calls: record them as usage with their own origin.
ALTER TABLE usage_records ADD COLUMN arena_reply_id BIGINT REFERENCES arena_replies(id) ON DELETE CASCADE;
ALTER TABLE usage_records ADD COLUMN judge_arena_turn_id BIGINT REFERENCES arena_turns(id) ON DELETE CASCADE;
ALTER TABLE usage_records DROP CONSTRAINT usage_one_origin;
ALTER TABLE usage_records ADD CONSTRAINT usage_one_origin
    CHECK (num_nonnulls(execution_run_id, message_id, judge_eval_run_id, arena_reply_id, judge_arena_turn_id) = 1);
CREATE INDEX idx_usage_arena_reply ON usage_records(arena_reply_id) WHERE arena_reply_id IS NOT NULL;
CREATE INDEX idx_usage_judge_arena_turn ON usage_records(judge_arena_turn_id) WHERE judge_arena_turn_id IS NOT NULL;
