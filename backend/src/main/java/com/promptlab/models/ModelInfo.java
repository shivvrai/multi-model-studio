package com.promptlab.models;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.OffsetDateTime;

/**
 * A model in the registry. Models are not built in: they are registered from the configured API keys
 * (source DISCOVERED, or CONFIGURED when pinned in OPENAI_MODELS / ANTHROPIC_MODELS) or added by an admin (MANUAL).
 *
 * @param available FALSE when the provider's key is missing or the key no longer lists the model
 * @param supportsEffort the provider reported that the model accepts a reasoning-effort setting
 */
public record ModelInfo(long id, String providerCode, String modelIdentifier, String displayName,
                        boolean supportsNativeJsonSchema, boolean supportsJsonMode, boolean supportsEffort,
                        int contextWindowTokens, int maxOutputTokens, boolean enabled, boolean available,
                        String source, OffsetDateTime lastSyncedAt, String notes, Pricing activePricing) {

    /** Can be selected for a run: an admin has it switched on and the provider currently offers it. */
    @JsonProperty("usable")
    public boolean usable() { return enabled && available; }

    ModelInfo withPricing(Pricing p) {
        return new ModelInfo(id, providerCode, modelIdentifier, displayName, supportsNativeJsonSchema, supportsJsonMode, supportsEffort,
                contextWindowTokens, maxOutputTokens, enabled, available, source, lastSyncedAt, notes, p);
    }
}
