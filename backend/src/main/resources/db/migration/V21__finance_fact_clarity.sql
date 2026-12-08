-- Fact quality tracking: clarity (CLEAR | VAGUE) on finance_facts and asked_clarifications tracking on ask_conversations.

ALTER TABLE finance_facts
    ADD COLUMN clarity VARCHAR(16) NOT NULL DEFAULT 'CLEAR'
        CHECK (clarity IN ('CLEAR', 'VAGUE'));

DROP INDEX IF EXISTS uq_finance_facts_active_user_key;

-- Keep at most one ACTIVE + CLEAR fact per (user, field_key); VAGUE / conflicting candidates live alongside until confirmed.
CREATE UNIQUE INDEX uq_finance_facts_active_user_key
    ON finance_facts(user_id, field_key)
    WHERE status = 'ACTIVE' AND clarity = 'CLEAR';

CREATE INDEX idx_finance_facts_user_clarity
    ON finance_facts(workspace_id, status, clarity);

ALTER TABLE ask_conversations
    ADD COLUMN asked_clarifications TEXT[] NOT NULL DEFAULT '{}';
