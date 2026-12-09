-- Detach historical experiments and usage_records from pruned sample prompts (keeping spend history intact),
-- then remove legacy finance/demo-specific sample prompts from Prompt Library & Ask picker.
UPDATE experiments
SET prompt_id = NULL, prompt_version_id = NULL
WHERE prompt_id IN (
    SELECT id FROM prompts WHERE lower(name) IN (
        'personal finance helper',
        'personal finance q&a assistant',
        'release notes for customers',
        'customer value classification',
        'synthetic payslip extraction',
        'support ticket triage'
    )
);

UPDATE usage_records
SET prompt_id = NULL
WHERE prompt_id IN (
    SELECT id FROM prompts WHERE lower(name) IN (
        'personal finance helper',
        'personal finance q&a assistant',
        'release notes for customers',
        'customer value classification',
        'synthetic payslip extraction',
        'support ticket triage'
    )
);

DELETE FROM prompts
WHERE lower(name) IN (
    'personal finance helper',
    'personal finance q&a assistant',
    'release notes for customers',
    'customer value classification',
    'synthetic payslip extraction',
    'support ticket triage'
);
