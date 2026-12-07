ALTER TABLE arena_replies
    ADD COLUMN IF NOT EXISTS ttft_ms INTEGER CHECK (ttft_ms >= 0);
