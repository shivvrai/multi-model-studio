-- Editable compare-chat answers and manual/edited golden-set reference answers.

ALTER TABLE arena_replies
    ADD COLUMN original_content TEXT,
    ADD COLUMN edited           BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN edited_by        BIGINT  REFERENCES users(id),
    ADD COLUMN edited_at        TIMESTAMPTZ;

ALTER TABLE arena_turns
    ADD COLUMN is_manual         BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN golden_source     VARCHAR(16) NOT NULL DEFAULT 'NONE'
        CHECK (golden_source IN ('NONE', 'MODEL', 'EDITED', 'MANUAL')),
    ADD COLUMN golden_answer     TEXT,
    ADD COLUMN golden_updated_by BIGINT      REFERENCES users(id),
    ADD COLUMN golden_updated_at TIMESTAMPTZ;

UPDATE arena_turns
SET golden_source = 'MODEL'
WHERE best_model_id IS NOT NULL AND golden_source = 'NONE';

CREATE INDEX idx_arena_turns_golden_any
    ON arena_turns(session_id)
    WHERE best_model_id IS NOT NULL OR golden_answer IS NOT NULL;
