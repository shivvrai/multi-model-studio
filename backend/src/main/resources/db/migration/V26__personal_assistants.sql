-- Private per-user custom system prompts (assistants) created inside Ask mode.
-- Owned strictly by personal_owner_id: visible, usable, editable, and deletable ONLY by that owner.

ALTER TABLE prompts
    ADD COLUMN personal_owner_id BIGINT REFERENCES users(id) ON DELETE CASCADE;

ALTER TABLE prompts
    DROP CONSTRAINT IF EXISTS prompts_workspace_id_name_key;

CREATE UNIQUE INDEX uq_prompts_shared_name
    ON prompts(workspace_id, name)
    WHERE personal_owner_id IS NULL;

CREATE UNIQUE INDEX uq_prompts_personal_name
    ON prompts(personal_owner_id, lower(name))
    WHERE personal_owner_id IS NOT NULL;

CREATE INDEX idx_prompts_personal_owner
    ON prompts(personal_owner_id)
    WHERE personal_owner_id IS NOT NULL;
