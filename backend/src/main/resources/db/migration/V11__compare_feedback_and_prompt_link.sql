-- Link compare sessions optionally to saved prompts and record per-user thumbs up/down feedback with comments.

ALTER TABLE arena_sessions
    ADD COLUMN prompt_id         BIGINT REFERENCES prompts(id) ON DELETE SET NULL,
    ADD COLUMN prompt_version_id BIGINT REFERENCES prompt_versions(id) ON DELETE SET NULL;

CREATE INDEX idx_arena_sessions_prompt ON arena_sessions(prompt_id) WHERE prompt_id IS NOT NULL;

CREATE TABLE compare_feedback (
    id                             BIGSERIAL    PRIMARY KEY,
    workspace_id                   BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    session_id                     BIGINT       NOT NULL REFERENCES arena_sessions(id) ON DELETE CASCADE,
    turn_id                        BIGINT       NOT NULL REFERENCES arena_turns(id) ON DELETE CASCADE,
    reply_id                       BIGINT       NOT NULL REFERENCES arena_replies(id) ON DELETE CASCADE,
    user_id                        BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    model_id                       BIGINT       NOT NULL REFERENCES models(id),
    prompt_id                      BIGINT       REFERENCES prompts(id) ON DELETE SET NULL,
    prompt_version_id              BIGINT       REFERENCES prompt_versions(id) ON DELETE SET NULL,
    system_prompt_snapshot         TEXT         NOT NULL DEFAULT '',
    question_snapshot              TEXT         NOT NULL,
    answer_snapshot                TEXT         NOT NULL DEFAULT '',
    vote                           SMALLINT     NOT NULL CHECK (vote IN (-1, 1)),
    comment                        VARCHAR(500),
    addressed_by_prompt_id         BIGINT       REFERENCES prompts(id) ON DELETE SET NULL,
    addressed_by_prompt_version_id BIGINT       REFERENCES prompt_versions(id) ON DELETE SET NULL,
    addressed_at                   TIMESTAMPTZ,
    created_at                     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at                     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_compare_feedback_reply_user UNIQUE (reply_id, user_id)
);

CREATE INDEX idx_compare_feedback_ws_created ON compare_feedback(workspace_id, created_at DESC);
CREATE INDEX idx_compare_feedback_prompt_model ON compare_feedback(workspace_id, prompt_id, model_id);
CREATE INDEX idx_compare_feedback_session ON compare_feedback(session_id);

INSERT INTO compare_feedback (
    workspace_id, session_id, turn_id, reply_id, user_id, model_id,
    prompt_id, prompt_version_id, system_prompt_snapshot, question_snapshot,
    answer_snapshot, vote, created_at, updated_at
)
SELECT u.workspace_id, s.id, t.id, r.id, s.owner_id, r.model_id,
       s.prompt_id, s.prompt_version_id, s.system_prompt, t.question,
       r.content, r.user_rating, r.created_at, r.updated_at
FROM arena_replies r
JOIN arena_turns t ON t.id = r.turn_id
JOIN arena_sessions s ON s.id = t.session_id
JOIN users u ON u.id = s.owner_id
WHERE r.user_rating IN (-1, 1)
ON CONFLICT (reply_id, user_id) DO NOTHING;
