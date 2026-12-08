ALTER TABLE model_pricing
    ADD COLUMN IF NOT EXISTS price_source VARCHAR(30) NOT NULL DEFAULT 'ADMIN'
        CHECK (price_source IN ('ADMIN', 'CATALOG', 'COMMUNITY'));

UPDATE model_pricing
SET price_source = 'CATALOG'
WHERE notes LIKE 'Filled in automatically%';
