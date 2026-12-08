-- Allow MEMORY_EXTRACTION usage origin and link Finance Ask chat answers to usage_records so Usage & Spend adds up.

ALTER TABLE usage_records
    ADD COLUMN IF NOT EXISTS ask_message_id BIGINT REFERENCES ask_messages(id) ON DELETE CASCADE;

DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN
        SELECT conname FROM pg_constraint
        WHERE conrelid = 'usage_records'::regclass
          AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%PROMPT_IMPROVEMENT%'
    LOOP
        EXECUTE format('ALTER TABLE usage_records DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE usage_records
    ADD CONSTRAINT usage_records_other_origin_check
    CHECK (other_origin IN ('PROMPT_IMPROVEMENT', 'HEALTH_CHECK', 'MEMORY_EXTRACTION'));

ALTER TABLE usage_records DROP CONSTRAINT IF EXISTS usage_one_origin;
ALTER TABLE usage_records ADD CONSTRAINT usage_one_origin
    CHECK (num_nonnulls(execution_run_id, message_id, judge_eval_run_id, arena_reply_id, judge_arena_turn_id, ask_message_id, other_origin) = 1);
