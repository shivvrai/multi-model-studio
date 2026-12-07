ALTER TABLE eval_runs
    ADD COLUMN IF NOT EXISTS judge_prompt_version VARCHAR(40);

ALTER TABLE arena_turns
    ADD COLUMN IF NOT EXISTS judge_prompt_version VARCHAR(40);
