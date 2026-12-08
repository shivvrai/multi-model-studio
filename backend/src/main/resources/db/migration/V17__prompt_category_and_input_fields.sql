-- Prompt categories for the consumer Ask picker, plus optional Ask/Playground run links in compare_feedback.

ALTER TABLE prompts
    ADD COLUMN category VARCHAR(80);

CREATE INDEX idx_prompts_category ON prompts(workspace_id, category);

UPDATE prompts SET category = 'Finance' WHERE category IS NULL AND lower(name) = 'synthetic payslip extraction';
UPDATE prompts SET category = 'Banking' WHERE category IS NULL AND lower(name) = 'customer value classification';
UPDATE prompts SET category = 'Customer Support' WHERE category IS NULL AND lower(name) = 'support ticket triage';
UPDATE prompts SET category = 'Product' WHERE category IS NULL AND lower(name) = 'release notes for customers';

ALTER TABLE compare_feedback
    ALTER COLUMN session_id DROP NOT NULL,
    ALTER COLUMN turn_id DROP NOT NULL,
    ALTER COLUMN reply_id DROP NOT NULL,
    ADD COLUMN experiment_id BIGINT REFERENCES experiments(id) ON DELETE CASCADE,
    ADD COLUMN execution_run_id BIGINT REFERENCES execution_runs(id) ON DELETE CASCADE;

CREATE UNIQUE INDEX uq_compare_feedback_exec_run_user
    ON compare_feedback(execution_run_id, user_id)
    WHERE execution_run_id IS NOT NULL;

CREATE INDEX idx_compare_feedback_exec_run
    ON compare_feedback(execution_run_id)
    WHERE execution_run_id IS NOT NULL;
