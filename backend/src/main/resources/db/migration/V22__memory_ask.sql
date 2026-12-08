-- Memory Ask: assistant memory scopes, general user_memories store (with migrated finance_facts),
-- general memory_keys catalogue, temporary chats, OpenRouter-style multi-model ask_messages metadata,
-- aggregate skip telemetry, and user memory_enabled toggle.

ALTER TABLE prompts
    ADD COLUMN memory_types TEXT[] NOT NULL DEFAULT ARRAY['PROFILE', 'PREFERENCE'],
    ADD COLUMN memory_write BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN icon VARCHAR(40);

UPDATE prompts
SET memory_types = ARRAY['PROFILE', 'FINANCE', 'WORK']
WHERE lower(COALESCE(category, '')) = 'finance';

ALTER TABLE users
    ADD COLUMN memory_enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE ask_conversations
    ADD COLUMN temporary BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_ask_conversations_temporary_created
    ON ask_conversations(temporary, created_at)
    WHERE temporary = TRUE;

ALTER TABLE ask_messages
    ADD COLUMN clarify_key VARCHAR(100),
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'SUCCEEDED' CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'TIMEOUT')),
    ADD COLUMN error_message TEXT,
    ADD COLUMN output_format VARCHAR(16) NOT NULL DEFAULT 'TEXT',
    ADD COLUMN structured_output_mode VARCHAR(24),
    ADD COLUMN json_parse_status VARCHAR(24),
    ADD COLUMN schema_validation_status VARCHAR(24),
    ADD COLUMN schema_errors JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN provider_metadata JSONB,
    ADD COLUMN ttft_ms INT;

CREATE INDEX idx_ask_messages_conv_model
    ON ask_messages(conversation_id, role, model_id, id);

CREATE TABLE memory_keys (
    key            VARCHAR(80)  PRIMARY KEY,
    memory_type    VARCHAR(24)  NOT NULL CHECK (memory_type IN ('PROFILE','PREFERENCE','WORK','EDUCATION','PERSONAL','GOAL','HEALTH','FINANCE','OTHER')),
    label          VARCHAR(120) NOT NULL,
    default_period VARCHAR(16)  NOT NULL DEFAULT 'NONE' CHECK (default_period IN ('MONTHLY','ANNUAL','NONE')),
    synonyms       TEXT[]       NOT NULL DEFAULT '{}',
    sensitive      BOOLEAN      NOT NULL DEFAULT FALSE,
    sort_order     INT          NOT NULL DEFAULT 0
);

INSERT INTO memory_keys (key, memory_type, label, default_period, synonyms, sensitive, sort_order) VALUES
  ('name',                  'PROFILE',    'Name',                   'NONE', ARRAY['my name','called','call me'], FALSE, 10),
  ('age_range',             'PROFILE',    'Age / age group',        'NONE', ARRAY['age','years old'], FALSE, 20),
  ('city',                  'PROFILE',    'City / location',        'NONE', ARRAY['live in','from','based in','moved to','relocated to','city','hometown'], FALSE, 30),
  ('languages',             'PROFILE',    'Languages',              'NONE', ARRAY['speak','languages','native language','fluent in'], FALSE, 40),
  ('pronouns',              'PROFILE',    'Pronouns',               'NONE', ARRAY['pronouns'], FALSE, 50),
  ('timezone',              'PROFILE',    'Time zone',              'NONE', ARRAY['timezone','time zone'], FALSE, 60),
  ('preferred_answer_style','PREFERENCE', 'Preferred answer style', 'NONE', ARRAY['short answers','brief answers','concise answers','detailed answers','step by step','bullet points','simple language'], FALSE, 70),
  ('learning_style',        'PREFERENCE', 'Learning style',         'NONE', ARRAY['visual learner','examples','analogies'], FALSE, 80),
  ('diet',                  'PREFERENCE', 'Diet preference',        'NONE', ARRAY['vegetarian','vegan','eggetarian','pescatarian','keto','diet'], FALSE, 90),
  ('occupation',            'WORK',       'Occupation / role',      'NONE', ARRAY['work as','job','profession','role','occupation','career'], FALSE, 100),
  ('employer',              'WORK',       'Employer / company',     'NONE', ARRAY['company','employer','work at','work for','organization','joined'], FALSE, 110),
  ('current_project',       'WORK',       'Current project',        'NONE', ARRAY['working on','current project','building'], FALSE, 120),
  ('skills',                'WORK',       'Skills & stack',         'NONE', ARRAY['skills','tech stack','experience in','good at'], FALSE, 130),
  ('education_level',       'EDUCATION',  'Education level',        'NONE', ARRAY['degree','studying','study','major','university','college','school'], FALSE, 140),
  ('exam_target',           'EDUCATION',  'Exam / certification',   'NONE', ARRAY['preparing for','exam','jee','neet','upsc','gate','cat','ielts','sat'], FALSE, 150),
  ('hobbies',               'PERSONAL',   'Hobbies & interests',    'NONE', ARRAY['hobby','hobbies','enjoy','love to','free time','weekend'], FALSE, 160),
  ('family_members_count',  'PERSONAL',   'Household / family',     'NONE', ARRAY['kids','children','dependents','family members','married','parents'], FALSE, 170),
  ('goals_short_term',      'GOAL',       'Short-term goals',       'NONE', ARRAY['goal','planning to','want to learn','aiming to','target this year'], FALSE, 180),
  ('goals_long_term',       'GOAL',       'Long-term goals',        'NONE', ARRAY['long term goal','in 5 years','dream'], FALSE, 190),
  ('health_notes',          'HEALTH',     'Health & wellness',      'NONE', ARRAY['allergy','allergic','medical','condition','medication','sleep','workout'], TRUE, 200),
  ('religion',              'PERSONAL',   'Religion / beliefs',     'NONE', ARRAY['religion','faith'], TRUE, 210),
  ('politics',              'PERSONAL',   'Political views',        'NONE', ARRAY['political','politics'], TRUE, 220),
  ('sexuality',             'PERSONAL',   'Sexual orientation',     'NONE', ARRAY['sexuality','orientation'], TRUE, 230),
  ('caste',                 'PERSONAL',   'Community / caste',      'NONE', ARRAY['caste'], TRUE, 240);

CREATE TABLE user_memories (
    id                     BIGSERIAL    PRIMARY KEY,
    workspace_id           BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    user_id                BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type                   VARCHAR(24)  NOT NULL CHECK (type IN ('PROFILE','PREFERENCE','WORK','EDUCATION','PERSONAL','GOAL','HEALTH','FINANCE','OTHER')),
    key                    VARCHAR(100) NOT NULL,
    text                   VARCHAR(400) NOT NULL,
    value                  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    clarity                VARCHAR(16)  NOT NULL DEFAULT 'CLEAR' CHECK (clarity IN ('CLEAR','VAGUE')),
    sensitive              BOOLEAN      NOT NULL DEFAULT FALSE,
    source                 VARCHAR(16)  NOT NULL CHECK (source IN ('FORM','CHAT','MANUAL','MIGRATED')),
    source_conversation_id BIGINT       REFERENCES ask_conversations(id) ON DELETE SET NULL,
    source_message_id      BIGINT       REFERENCES ask_messages(id) ON DELETE SET NULL,
    source_assistant_name  VARCHAR(160),
    quote                  VARCHAR(200),
    confidence             NUMERIC(3,2) NOT NULL DEFAULT 1.00,
    status                 VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','SUPERSEDED','DELETED')),
    supersedes_id          BIGINT       REFERENCES user_memories(id) ON DELETE SET NULL,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_user_memories_active_clear
    ON user_memories(user_id, key)
    WHERE status = 'ACTIVE' AND clarity = 'CLEAR';

CREATE INDEX idx_user_memories_user_history
    ON user_memories(user_id, key, id DESC);

CREATE INDEX idx_user_memories_ws_type
    ON user_memories(workspace_id, status, type, clarity);

-- Copy any existing finance_facts rows into user_memories (type = FINANCE), preserving IDs and supersedes chains.
-- Keeping finance_facts intact read-only for backward verification; new writes go strictly to user_memories.
INSERT INTO user_memories (
    id, workspace_id, user_id, type, key, text, value, clarity, sensitive,
    source, source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
    status, supersedes_id, created_at, updated_at
)
SELECT
    ff.id,
    ff.workspace_id,
    ff.user_id,
    'FINANCE',
    ff.field_key,
    COALESCE(fld.label, ff.field_key) || ': ' || COALESCE(
        CASE
            WHEN (ff.value->>'amount') IS NOT NULL THEN '₹' || (ff.value->>'amount')
            ELSE ff.value->>'text'
        END, ''),
    ff.value,
    ff.clarity,
    FALSE,
    ff.source,
    am.conversation_id,
    ff.source_message_id,
    p.name,
    ff.quote,
    ff.confidence,
    ff.status,
    ff.supersedes_id,
    ff.created_at,
    ff.created_at
FROM finance_facts ff
LEFT JOIN finance_fields fld ON fld.key = ff.field_key
LEFT JOIN ask_messages am ON am.id = ff.source_message_id
LEFT JOIN ask_conversations ac ON ac.id = am.conversation_id
LEFT JOIN prompts p ON p.id = ac.prompt_id
ON CONFLICT DO NOTHING;

SELECT setval(pg_get_serial_sequence('user_memories', 'id'),
              GREATEST(COALESCE((SELECT MAX(id) FROM user_memories), 1), 1),
              (SELECT COUNT(*) > 0 FROM user_memories));

-- Aggregate-only counter for admin card (skipped OTHER/HYPOTHETICAL detections; stores counts only, zero text).
CREATE TABLE memory_skip_stats (
    workspace_id BIGINT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    reason       VARCHAR(24) NOT NULL CHECK (reason IN ('OTHER', 'HYPOTHETICAL')),
    total_count  BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (workspace_id, reason)
);
