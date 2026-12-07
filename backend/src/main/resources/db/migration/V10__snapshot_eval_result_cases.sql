ALTER TABLE eval_results
    ADD COLUMN IF NOT EXISTS case_name VARCHAR(160),
    ADD COLUMN IF NOT EXISTS variable_values JSONB,
    ADD COLUMN IF NOT EXISTS expected_output TEXT,
    ADD COLUMN IF NOT EXISTS checks JSONB,
    ADD COLUMN IF NOT EXISTS case_position INTEGER;

UPDATE eval_results r
SET case_name = c.name,
    variable_values = c.variable_values,
    expected_output = c.expected_output,
    checks = c.checks,
    case_position = c.position
FROM eval_cases c
WHERE c.id = r.case_id
  AND r.case_name IS NULL;
