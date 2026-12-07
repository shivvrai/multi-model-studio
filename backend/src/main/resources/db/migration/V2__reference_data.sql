-- Reference data. Demo users (which need bcrypt hashes) are created by DemoDataSeeder at startup.

INSERT INTO workspaces (name) VALUES ('Demo Workspace');

INSERT INTO roles (name, description) VALUES
  ('ADMIN',          'Manage users, roles, models, provider configuration and workspace settings'),
  ('PROMPT_CREATOR', 'Create and save prompts'),
  ('PROMPT_WRITER',  'Edit prompts they are authorized to modify'),
  ('CONSUMER',       'Execute approved prompts and view permitted results'),
  ('ANALYST',        'Access usage and spend analytics');

INSERT INTO providers (code, display_name, base_url, api_key_env_var, docs_url) VALUES
  ('openai',    'OpenAI',    'https://api.openai.com/v1',    'OPENAI_API_KEY',    'https://developers.openai.com/api/docs/models'),
  ('anthropic', 'Anthropic', 'https://api.anthropic.com',    'ANTHROPIC_API_KEY', 'https://platform.claude.com/docs/en/about-claude/models/overview');

-- Model identifiers and prices verified on 2026-12-05 against:
--   https://developers.openai.com/api/docs/pricing  and  https://developers.openai.com/api/docs/models/compare
--   https://platform.claude.com/docs/en/about-claude/pricing
-- Model lists change: edit them in the Model Registry page rather than trusting this seed forever.
INSERT INTO models (provider_code, model_identifier, display_name, supports_native_json_schema, supports_json_mode,
                    context_window_tokens, max_output_tokens, notes) VALUES
  ('openai',    'gpt-6-luna',        'GPT-6 Luna',        TRUE, TRUE, 272000,  16384, 'OpenAI small "efficient" tier; Chat Completions + Structured Outputs.'),
  ('openai',    'gpt-5-nano',        'GPT-5 nano',        TRUE, TRUE, 272000,  16384, 'Cheapest OpenAI text model on the pricing page.'),
  ('anthropic', 'claude-haiku-5-5',  'Claude Haiku 5.5',  TRUE, FALSE, 1000000, 16384, 'Cheapest current Claude model. Prompts over 100K tokens are billed at a higher rate.'),
  ('anthropic', 'claude-sonnet-5-5', 'Claude Sonnet 5.5', TRUE, FALSE, 1000000, 16384, 'Current Sonnet.');

INSERT INTO model_pricing (model_id, version, input_price_per_mtok, output_price_per_mtok, cached_input_price_per_mtok,
                           long_context_threshold_tokens, long_input_price_per_mtok, long_output_price_per_mtok,
                           source_url, verified_on, notes)
SELECT m.id, 1, p.inp, p.outp, p.cached, p.thr, p.linp, p.loutp, p.src, DATE '2026-12-05', p.notes
FROM models m
JOIN (VALUES
  ('gpt-6-luna',        0.10::numeric, 0.50::numeric, 0.01::numeric,  NULL::int, NULL::numeric, NULL::numeric, 'https://developers.openai.com/api/docs/pricing', 'Standard tier, short context.'),
  ('gpt-5-nano',        0.05,          0.40,          0.005,          NULL,      NULL,          NULL,          'https://developers.openai.com/api/docs/pricing', 'Standard tier.'),
  ('claude-haiku-5-5',  0.10,          0.50,          0.01,           100000,    0.50,          2.50,          'https://platform.claude.com/docs/en/about-claude/pricing', 'Prompts > 100K input tokens use the long-context rates.'),
  ('claude-sonnet-5-5', 2.00,          10.00,         0.10,           NULL,      NULL,          NULL,          'https://platform.claude.com/docs/en/about-claude/pricing', 'Standard rate across 1M context.')
) AS p(mid, inp, outp, cached, thr, linp, loutp, src, notes) ON p.mid = m.model_identifier;

INSERT INTO projects (workspace_id, name, description)
SELECT id, 'Payroll Extraction', 'Synthetic payroll / tax document extraction demo (fictional data only).'
FROM workspaces WHERE name = 'Demo Workspace';

INSERT INTO workspace_settings (workspace_id, setting_key, setting_value)
SELECT w.id, s.k, s.v FROM workspaces w,
  (VALUES ('context.char_budget', '16000'),
          ('context.recent_messages', '8'),
          ('context.relevant_messages', '3'),
          ('context.max_memories', '5'),
          ('execution.timeout_seconds', '60'),
          ('execution.max_output_tokens', '4096'),
          ('chat.system_instructions', 'You are a helpful assistant inside PromptLab, a multi-model playground. Use the provided shared context (thread summary, saved memories and earlier messages) when relevant. All financial data in this workspace is synthetic.')
  ) AS s(k, v)
WHERE w.name = 'Demo Workspace';
