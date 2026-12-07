package com.promptlab.providers;

/** Normalised token usage. input includes cached input; output includes reasoning/thinking tokens. */
public record TokenUsage(int inputTokens, int outputTokens, int cachedInputTokens, int reasoningTokens, UsageSource source) {
    public int totalTokens() { return inputTokens + outputTokens; }

    /** Rough, provider-agnostic estimate (~4 characters per token). Always labelled as an estimate. */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        return Math.max(1, (int) Math.ceil(text.length() / 4.0));
    }
}
