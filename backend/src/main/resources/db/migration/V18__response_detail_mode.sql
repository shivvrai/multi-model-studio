ALTER TABLE experiments
    ADD COLUMN response_detail VARCHAR(16) NOT NULL DEFAULT 'MEDIUM'
        CHECK (response_detail IN ('LOW', 'MEDIUM', 'HIGH'));
