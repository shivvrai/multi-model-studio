package com.promptlab.providers;

import com.promptlab.models.ModelInfo;

import java.util.List;

/** Normalised token usage. input includes cached input; output includes reasoning/thinking tokens. */
public record TokenUsage(int inputTokens, int outputTokens, int cachedInputTokens, int reasoningTokens, UsageSource source) {
    public int totalTokens() { return inputTokens + outputTokens; }

    /** Rough, provider-agnostic estimate (~4 characters per token). Always labelled as an estimate. */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        return Math.max(1, (int) Math.ceil(text.length() / 4.0));
    }

    /** Estimates total input tokens across an optional system prompt and message list. */
    public static int estimateTokens(String system, List<ChatMessage> messages) {
        int total = estimateTokens(system);
        if (messages != null) {
            for (ChatMessage m : messages) total += estimateTokens(m.content());
        }
        return total;
    }

    /**
     * Returns an explanatory error message when the estimated input plus reserved output budget exceeds the model's
     * configured context window, or {@code null} when it fits.
     */
    public static String contextWindowError(ModelInfo model, int approxInputTokens, int maxOutputTokens) {
        if (approxInputTokens + maxOutputTokens <= model.contextWindowTokens()) return null;
        return "Estimated input (~" + approxInputTokens + " tokens) plus max output (" + maxOutputTokens
                + " tokens) exceeds " + model.modelIdentifier() + "'s context window ("
                + model.contextWindowTokens() + " tokens). Shorten the input, lower \"Max output tokens\" in Settings, "
                + "or adjust the model's context window in Model Registry.";
    }
}
