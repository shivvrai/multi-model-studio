-- Support pinning Ask conversations to the top of Recent Chats like ChatGPT.
ALTER TABLE ask_conversations
    ADD COLUMN pinned BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_ask_conversations_user_pin
    ON ask_conversations(user_id, pinned DESC, updated_at DESC, id DESC);
