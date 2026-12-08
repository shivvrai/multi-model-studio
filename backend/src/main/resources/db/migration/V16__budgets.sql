-- Monthly spend limits per user or per model. Spend is read from cost_records; nothing here blocks a run,
-- the app warns near and over the limit (Usage & Spend, and the cost estimate before a run).
CREATE TABLE IF NOT EXISTS budgets (
    id                 BIGSERIAL PRIMARY KEY,
    workspace_id       BIGINT        NOT NULL REFERENCES workspaces(id),
    scope              VARCHAR(10)   NOT NULL CHECK (scope IN ('USER', 'MODEL')),
    user_id            BIGINT        REFERENCES users(id) ON DELETE CASCADE,
    model_id           BIGINT        REFERENCES models(id) ON DELETE CASCADE,
    monthly_limit_usd  NUMERIC(18,8) NOT NULL CHECK (monthly_limit_usd > 0),
    warn_percent       INTEGER       NOT NULL DEFAULT 80 CHECK (warn_percent BETWEEN 1 AND 100),
    created_by         BIGINT        NOT NULL REFERENCES users(id),
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT budget_target CHECK (
        (scope = 'USER' AND user_id IS NOT NULL AND model_id IS NULL)
        OR (scope = 'MODEL' AND model_id IS NOT NULL AND user_id IS NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_budget_user ON budgets(workspace_id, user_id) WHERE scope = 'USER';
CREATE UNIQUE INDEX IF NOT EXISTS uq_budget_model ON budgets(workspace_id, model_id) WHERE scope = 'MODEL';
CREATE INDEX IF NOT EXISTS idx_usage_user_created ON usage_records(user_id, created_at);
