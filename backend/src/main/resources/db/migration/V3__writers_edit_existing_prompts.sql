-- The assignment brief gives PROMPT_WRITER the right to edit any existing (non-archived) prompt,
-- so per-prompt editor grants are no longer needed. Every content edit still creates a new immutable version.
DROP TABLE IF EXISTS prompt_editors;
