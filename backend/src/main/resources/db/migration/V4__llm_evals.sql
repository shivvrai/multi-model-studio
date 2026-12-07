-- LLM evals: reusable test cases for a prompt, run across models and graded automatically.
-- Each case x model execution is an ordinary experiment run, so tokens, latency and cost are tracked like any playground run.

CREATE TABLE eval_suites (
    id           BIGSERIAL PRIMARY KEY,
    workspace_id BIGINT       NOT NULL REFERENCES workspaces(id),
    prompt_id    BIGINT       NOT NULL REFERENCES prompts(id) ON DELETE CASCADE,
    name         VARCHAR(160) NOT NULL,
    description  TEXT,
    created_by   BIGINT       NOT NULL REFERENCES users(id),
    -- Deleting a suite archives it, so past runs and the usage/cost of their model and judge calls stay on record.
    archived     BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_eval_suite_name ON eval_suites(prompt_id, lower(name)) WHERE NOT archived;
CREATE INDEX idx_eval_suites_workspace ON eval_suites(workspace_id, updated_at DESC);

-- A test case: values for the prompt's variables, an optional reference answer, and the checks that grade the output.
CREATE TABLE eval_cases (
    id              BIGSERIAL PRIMARY KEY,
    suite_id        BIGINT       NOT NULL REFERENCES eval_suites(id) ON DELETE CASCADE,
    name            VARCHAR(160) NOT NULL,
    variable_values JSONB        NOT NULL DEFAULT '{}'::jsonb,
    expected_output TEXT,
    checks          JSONB        NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(checks) = 'array'),
    position        INTEGER      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_eval_cases_suite ON eval_cases(suite_id, position, id);

-- One run of a suite against a set of models, pinned to one prompt version.
CREATE TABLE eval_runs (
    id                BIGSERIAL PRIMARY KEY,
    suite_id          BIGINT      NOT NULL REFERENCES eval_suites(id) ON DELETE CASCADE,
    prompt_version_id BIGINT      NOT NULL REFERENCES prompt_versions(id),
    user_id           BIGINT      NOT NULL REFERENCES users(id),
    status            VARCHAR(20) NOT NULL CHECK (status IN ('RUNNING','COMPLETED','FAILED')),
    execution_mode    VARCHAR(10) NOT NULL CHECK (execution_mode IN ('DEMO','LIVE')),
    model_ids         JSONB       NOT NULL,
    judge_model_id    BIGINT      REFERENCES models(id),
    case_count        INTEGER     NOT NULL CHECK (case_count >= 0),
    error_message     TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at      TIMESTAMPTZ
);
CREATE INDEX idx_eval_runs_suite ON eval_runs(suite_id, created_at DESC);

-- Experiments created by an eval run are tagged so the playground history can leave them out. The source stays EVAL
-- even if the suite is deleted later (eval_run_id then becomes NULL but the runs, usage and cost history are kept).
ALTER TABLE experiments ADD COLUMN source VARCHAR(20) NOT NULL DEFAULT 'PLAYGROUND' CHECK (source IN ('PLAYGROUND','EVAL'));
ALTER TABLE experiments ADD COLUMN eval_run_id BIGINT REFERENCES eval_runs(id) ON DELETE SET NULL;
CREATE INDEX idx_experiments_eval_run ON experiments(eval_run_id) WHERE eval_run_id IS NOT NULL;

-- The grade for one case on one model. score = share of graded checks that passed (0..1).
CREATE TABLE eval_results (
    id               BIGSERIAL PRIMARY KEY,
    eval_run_id      BIGINT       NOT NULL REFERENCES eval_runs(id) ON DELETE CASCADE,
    case_id          BIGINT       NOT NULL REFERENCES eval_cases(id) ON DELETE CASCADE,
    model_id         BIGINT       NOT NULL REFERENCES models(id),
    execution_run_id BIGINT       REFERENCES execution_runs(id) ON DELETE SET NULL,
    passed           BOOLEAN      NOT NULL,
    score            NUMERIC(5,4) NOT NULL CHECK (score >= 0 AND score <= 1),
    check_results    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    judge_score      NUMERIC(4,2),
    judge_reason     TEXT,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_eval_result UNIQUE (eval_run_id, case_id, model_id)
);
CREATE INDEX idx_eval_results_run ON eval_results(eval_run_id, model_id);

-- LLM-as-judge calls are billed model calls too: record them as usage with their own origin.
ALTER TABLE usage_records ADD COLUMN judge_eval_run_id BIGINT REFERENCES eval_runs(id) ON DELETE CASCADE;
ALTER TABLE usage_records DROP CONSTRAINT usage_one_origin;
ALTER TABLE usage_records ADD CONSTRAINT usage_one_origin CHECK (num_nonnulls(execution_run_id, message_id, judge_eval_run_id) = 1);
CREATE INDEX idx_usage_judge_eval_run ON usage_records(judge_eval_run_id) WHERE judge_eval_run_id IS NOT NULL;
