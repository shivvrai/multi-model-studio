-- Model calls that belong to no run, message, judge or compare answer (Improvements "Suggest fix", admin health-check
-- probes) are still billed, so they get their own origin and are counted on Usage & Spend.
ALTER TABLE usage_records ADD COLUMN IF NOT EXISTS other_origin VARCHAR(30)
    CHECK (other_origin IN ('PROMPT_IMPROVEMENT', 'HEALTH_CHECK'));
ALTER TABLE usage_records DROP CONSTRAINT IF EXISTS usage_one_origin;
ALTER TABLE usage_records ADD CONSTRAINT usage_one_origin
    CHECK (num_nonnulls(execution_run_id, message_id, judge_eval_run_id, arena_reply_id, judge_arena_turn_id, other_origin) = 1);
