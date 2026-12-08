-- Finance Ask: catalogue of financial fields, bitemporal user facts, private Ask chat transcripts, and consent state.

CREATE TABLE finance_fields (
    key            VARCHAR(80)  PRIMARY KEY,
    label          VARCHAR(120) NOT NULL,
    field_group    VARCHAR(20)  NOT NULL CHECK (field_group IN ('INCOME', 'DEDUCTION', 'TAX', 'LOAN', 'OTHER')),
    default_period VARCHAR(16)  NOT NULL CHECK (default_period IN ('MONTHLY', 'ANNUAL', 'NONE')),
    synonyms       TEXT[]       NOT NULL DEFAULT '{}',
    sort_order     INT          NOT NULL DEFAULT 0
);

INSERT INTO finance_fields (key, label, field_group, default_period, synonyms, sort_order) VALUES
  ('gross_salary',      'Gross salary',                'INCOME',    'MONTHLY', ARRAY['gross pay','gross','total salary','monthly gross','kul salary'], 10),
  ('basic',             'Basic salary',                'INCOME',    'MONTHLY', ARRAY['basic pay','basic salary','mool vetan'], 20),
  ('hra',               'HRA',                         'INCOME',    'MONTHLY', ARRAY['house rent allowance','hra allowance'], 30),
  ('special_allowance', 'Special allowance',           'INCOME',    'MONTHLY', ARRAY['special pay','other allowance'], 40),
  ('bonus',             'Bonus',                       'INCOME',    'ANNUAL',  ARRAY['annual bonus','performance bonus','diwali bonus','variable pay','incentive'], 50),
  ('freelance_income',  'Freelance income',            'INCOME',    'MONTHLY', ARRAY['freelancing','freelance','side income','consulting','contract income'], 60),
  ('rental_income',     'Rental income',               'INCOME',    'MONTHLY', ARRAY['rent received','kiraya income'], 70),
  ('other_income',      'Other income',                'INCOME',    'ANNUAL',  ARRAY['interest income','dividend','misc income','other earnings'], 80),
  ('net_pay',           'Net pay',                     'INCOME',    'MONTHLY', ARRAY['take-home','take home','in-hand','in hand','net salary','haath mein'], 90),
  ('pf',                'Provident Fund (PF)',         'DEDUCTION', 'MONTHLY', ARRAY['epf','provident fund','pf employee','pf deduction'], 100),
  ('professional_tax',  'Professional tax',            'DEDUCTION', 'MONTHLY', ARRAY['pt','prof tax'], 110),
  ('rent_paid',         'Rent paid',                   'DEDUCTION', 'MONTHLY', ARRAY['house rent','kiraya','monthly rent','paying rent'], 120),
  ('section_80c',       'Section 80C investments',     'DEDUCTION', 'ANNUAL',  ARRAY['80c','elss','ppf','lic'], 130),
  ('section_80d',       'Section 80D health insurance', 'DEDUCTION','ANNUAL',  ARRAY['80d','health insurance','medical insurance','mediclaim'], 140),
  ('tds',               'TDS / Tax deducted',          'TAX',       'MONTHLY', ARRAY['tax deducted','income tax deducted','tds deducted','tax cut'], 150),
  ('tax_regime',        'Tax regime',                  'TAX',       'NONE',    ARRAY['new regime','old regime','regime'], 160),
  ('home_loan_emi',     'Home loan EMI',               'LOAN',      'MONTHLY', ARRAY['emi','housing loan','home loan','mortgage emi'], 170),
  ('employer',          'Employer',                    'OTHER',     'NONE',    ARRAY['company','employer name','organization','office'], 180),
  ('pay_month',         'Pay month',                   'OTHER',     'NONE',    ARRAY['salary month','payslip month','month'], 190),
  ('financial_year',    'Financial year',              'OTHER',     'NONE',    ARRAY['fy','tax year','assessment year'], 200);

CREATE TABLE ask_conversations (
    id           BIGSERIAL    PRIMARY KEY,
    workspace_id BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    user_id      BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    prompt_id    BIGINT       REFERENCES prompts(id) ON DELETE SET NULL,
    model_id     BIGINT       REFERENCES models(id),
    title        VARCHAR(200) NOT NULL DEFAULT 'Finance chat',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_ask_conversations_user ON ask_conversations(user_id, updated_at DESC, id DESC);

CREATE TABLE ask_messages (
    id              BIGSERIAL   PRIMARY KEY,
    conversation_id BIGINT      NOT NULL REFERENCES ask_conversations(id) ON DELETE CASCADE,
    role            VARCHAR(16) NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    model_id        BIGINT      REFERENCES models(id),
    content         TEXT        NOT NULL,
    response_detail VARCHAR(16) NOT NULL DEFAULT 'MEDIUM',
    citations       JSONB       NOT NULL DEFAULT '[]',
    verification    JSONB,
    memory_events   JSONB       NOT NULL DEFAULT '[]',
    input_tokens    INT,
    output_tokens   INT,
    cost            NUMERIC(18, 8),
    latency_ms      INT,
    is_demo         BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_ask_messages_conv ON ask_messages(conversation_id, id);

CREATE TABLE finance_facts (
    id                BIGSERIAL    PRIMARY KEY,
    workspace_id      BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    user_id           BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    field_key         VARCHAR(100) NOT NULL,
    value             JSONB        NOT NULL,
    source            VARCHAR(16)  NOT NULL CHECK (source IN ('FORM', 'CHAT', 'MANUAL')),
    source_message_id BIGINT       REFERENCES ask_messages(id) ON DELETE SET NULL,
    quote             VARCHAR(200),
    confidence        NUMERIC(3, 2) NOT NULL DEFAULT 1.00,
    status            VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUPERSEDED', 'DELETED')),
    supersedes_id     BIGINT       REFERENCES finance_facts(id) ON DELETE SET NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_finance_facts_active_user_key
    ON finance_facts(user_id, field_key)
    WHERE status = 'ACTIVE';

CREATE INDEX idx_finance_facts_user_history
    ON finance_facts(user_id, field_key, id DESC);

CREATE TABLE finance_consents (
    user_id        BIGINT      PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    remember_facts BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
