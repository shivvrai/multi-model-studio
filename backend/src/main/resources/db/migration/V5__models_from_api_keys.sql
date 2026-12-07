-- Models now come from the configured API keys: on start (and from Model Registry > "Refresh from API keys") the
-- backend asks each provider which models the key can use and registers those. Nothing is pre-seeded any more.
ALTER TABLE models ADD COLUMN source VARCHAR(20) NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL', 'DISCOVERED', 'CONFIGURED'));
-- FALSE when the provider's key is missing or the provider no longer lists the model. Runs need enabled AND available.
ALTER TABLE models ADD COLUMN available BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE models ADD COLUMN supports_effort BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE models ADD COLUMN last_synced_at TIMESTAMPTZ;

-- Remove the four models that V2 seeded, unless something already used them (then they stay for history but are
-- unavailable until a key lists them again).
CREATE TEMP TABLE v5_seeded ON COMMIT DROP AS
SELECT id FROM models
WHERE (provider_code, model_identifier) IN (('openai', 'gpt-6-luna'), ('openai', 'gpt-5-nano'),
                                            ('anthropic', 'claude-haiku-5-5'), ('anthropic', 'claude-sonnet-5-5'))
  AND id NOT IN (SELECT model_id FROM execution_runs
                 UNION SELECT model_id FROM usage_records
                 UNION SELECT model_id FROM conversation_messages WHERE model_id IS NOT NULL
                 UNION SELECT model_id FROM eval_results
                 UNION SELECT judge_model_id FROM eval_runs WHERE judge_model_id IS NOT NULL);
DELETE FROM model_pricing WHERE model_id IN (SELECT id FROM v5_seeded);
DELETE FROM models WHERE id IN (SELECT id FROM v5_seeded);
UPDATE models SET source = 'DISCOVERED', available = FALSE
WHERE (provider_code, model_identifier) IN (('openai', 'gpt-6-luna'), ('openai', 'gpt-5-nano'),
                                            ('anthropic', 'claude-haiku-5-5'), ('anthropic', 'claude-sonnet-5-5'));

-- A chat assistant that answers like a normal chatbot (only replaces the old default, never an admin's own text).
UPDATE workspace_settings
SET setting_value = 'You are a helpful, knowledgeable assistant. Answer the latest user message directly and naturally, the way a good chatbot would: lead with the answer, keep it as short as the question allows, and use Markdown (lists, tables, code blocks) when it makes the answer easier to read. Use the shared context you are given (thread summary, saved memories, earlier messages) when it is relevant. Never invent facts, memories or earlier messages; if you do not know or the context does not say, say so. Ask one short clarifying question when a request is ambiguous.',
    updated_at = now()
WHERE setting_key = 'chat.system_instructions'
  AND setting_value = 'You are a helpful assistant inside PromptLab, a multi-model playground. Use the provided shared context (thread summary, saved memories and earlier messages) when relevant. All financial data in this workspace is synthetic.';

-- A chatbot should remember more than the last four exchanges: 20 recent messages within ~8K tokens of context.
-- Only untouched defaults are raised; values an admin changed on the Settings page stay as they are.
UPDATE workspace_settings SET setting_value = '20', updated_at = now()
WHERE setting_key = 'context.recent_messages' AND setting_value = '8';
UPDATE workspace_settings SET setting_value = '32000', updated_at = now()
WHERE setting_key = 'context.char_budget' AND setting_value = '16000';
-- Larger models can take more than a minute for a long answer.
UPDATE workspace_settings SET setting_value = '120', updated_at = now()
WHERE setting_key = 'execution.timeout_seconds' AND setting_value = '60';
