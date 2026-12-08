package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Normalised request handed to every adapter.
 * @param outputFormat TEXT or JSON
 * @param schema optional JSON Schema (only with JSON)
 * @param effort optional reasoning effort (low/medium/high) for models that report effort support; null = the model's default
 */
public record ProviderRequest(String providerCode, String modelIdentifier, String system, List<ChatMessage> messages,
                              String outputFormat, JsonNode schema, int maxOutputTokens,
                              boolean supportsNativeJsonSchema, boolean supportsJsonMode, int attempt, String effort) {
    public ProviderRequest {
        outputFormat = "JSON".equalsIgnoreCase(outputFormat) ? "JSON" : "TEXT";
        if (!"JSON".equals(outputFormat)) schema = null;
    }

    public ProviderRequest(String providerCode, String modelIdentifier, String system, List<ChatMessage> messages,
                           String outputFormat, JsonNode schema, int maxOutputTokens,
                           boolean supportsNativeJsonSchema, boolean supportsJsonMode, int attempt) {
        this(providerCode, modelIdentifier, system, messages, outputFormat, schema, maxOutputTokens, supportsNativeJsonSchema, supportsJsonMode, attempt, null);
    }

    public ProviderRequest(String providerCode, String modelIdentifier, String system, List<ChatMessage> messages,
                           String outputFormat, JsonNode schema, int maxOutputTokens,
                           boolean supportsNativeJsonSchema, boolean supportsJsonMode) {
        this(providerCode, modelIdentifier, system, messages, outputFormat, schema, maxOutputTokens, supportsNativeJsonSchema, supportsJsonMode, 1, null);
    }

    public boolean wantsJson() { return "JSON".equalsIgnoreCase(outputFormat); }
}
