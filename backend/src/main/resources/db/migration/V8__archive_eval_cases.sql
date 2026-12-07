-- Preserve historical eval_results when a test case is deleted after runs exist.
ALTER TABLE eval_cases
    ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_eval_cases_active ON eval_cases(suite_id, position, id) WHERE NOT archived;
