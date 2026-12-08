-- Allow General assistant to read non-sensitive personal, work, education, and goal memories (matching ChatGPT defaults).
UPDATE prompts
SET memory_types = ARRAY['PROFILE', 'PREFERENCE', 'WORK', 'EDUCATION', 'PERSONAL', 'GOAL', 'OTHER']
WHERE lower(name) = 'general assistant';
