package com.promptlab.providers;

import java.util.Map;

/**
 * @param structuredOutputMode NATIVE_SCHEMA, JSON_MODE, PROMPT_ONLY or NONE: what the provider was actually asked to do
 * @param metadata provider-specific details worth keeping (response id, finish reason, ...); never secrets
 */
public record ProviderResult(String text, TokenUsage usage, String structuredOutputMode, Map<String, Object> metadata, boolean demo) {}
