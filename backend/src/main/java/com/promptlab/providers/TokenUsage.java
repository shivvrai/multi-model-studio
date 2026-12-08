package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import com.promptlab.models.ModelInfo;

import java.util.List;
import java.util.Locale;

/**
 * Normalised token usage and local BPE token counting via {@code com.knuddels:jtiktoken}.
 * input includes cached input; output includes reasoning/thinking tokens.
 */
public record TokenUsage(int inputTokens, int outputTokens, int cachedInputTokens, int reasoningTokens, UsageSource source) {
    private static final EncodingRegistry REGISTRY = Encodings.newLazyEncodingRegistry();
    private static final Encoding O200K = REGISTRY.getEncoding(EncodingType.O200K_BASE);
    private static final Encoding CL100K = REGISTRY.getEncoding(EncodingType.CL100K_BASE);
    private static final int TOKENS_PER_MESSAGE = 4;
    private static final int REPLY_PRIMING_TOKENS = 3;

    public int totalTokens() { return inputTokens + outputTokens; }

    /** Selects o200k_base for current OpenAI models (gpt-4o/4.1/4.5/5/6, o1/o3/o4) and cl100k_base for legacy ones. */
    public static EncodingType encodingTypeFor(String providerCode, String modelIdentifier) {
        if ("openai".equalsIgnoreCase(providerCode) && modelIdentifier != null) {
            String m = modelIdentifier.trim().toLowerCase(Locale.ROOT);
            if (m.startsWith("gpt-3.5")
                    || m.startsWith("text-")
                    || m.startsWith("davinci")
                    || m.startsWith("curie")
                    || m.startsWith("babbage")
                    || m.startsWith("ada")
                    || (m.startsWith("gpt-4") && !m.startsWith("gpt-4o") && !m.startsWith("gpt-4.1") && !m.startsWith("gpt-4.5"))) {
                return EncodingType.CL100K_BASE;
            }
        }
        return EncodingType.O200K_BASE;
    }

    /** Counts raw text tokens using jtiktoken (o200k_base by default). */
    public static int estimateTokens(String text) {
        return estimateTokens(text, EncodingType.O200K_BASE);
    }

    public static int estimateTokens(String text, EncodingType type) {
        if (text == null || text.isEmpty()) return 0;
        Encoding enc = type == EncodingType.CL100K_BASE ? CL100K : O200K;
        return Math.max(1, enc.countTokensOrdinary(text));
    }

    public static int estimateTokens(String system, List<ChatMessage> messages) {
        return estimateTokens(null, null, system, messages);
    }

    /** Counts tokens for a system prompt and chat messages, including per-message framing overhead. */
    public static int estimateTokens(String providerCode, String modelIdentifier, String system, List<ChatMessage> messages) {
        EncodingType type = encodingTypeFor(providerCode, modelIdentifier);
        int total = 0;
        int count = 0;
        if (system != null && !system.isBlank()) {
            total += estimateTokens(system, type) + TOKENS_PER_MESSAGE;
            count++;
        }
        if (messages != null) {
            for (ChatMessage m : messages) {
                if (m.content() != null && !m.content().isBlank()) {
                    total += estimateTokens(m.content(), type) + TOKENS_PER_MESSAGE;
                    count++;
                }
            }
        }
        return count > 0 ? total + REPLY_PRIMING_TOKENS : 0;
    }

    /**
     * Full input token count for a request as sent to {@code model}: message framing overhead plus any JSON
     * instruction or schema text appended to the prompt when native structured output is not used.
     */
    public static int estimateRequestTokens(ModelInfo model, String system, List<ChatMessage> messages,
                                            String outputFormat, JsonNode schema) {
        String baseSystem = system == null ? "" : system;
        boolean wantsJson = "JSON".equalsIgnoreCase(outputFormat);
        String effectiveSystem = baseSystem;
        if (wantsJson) {
            String structuredMode = schema != null && !schema.isNull() && model.supportsNativeJsonSchema()
                    ? "NATIVE_SCHEMA"
                    : (model.supportsJsonMode() ? "JSON_MODE" : "PROMPT_ONLY");
            if ("openai".equalsIgnoreCase(model.providerCode()) || !"NATIVE_SCHEMA".equals(structuredMode)) {
                ProviderRequest dummy = new ProviderRequest(model.providerCode(), model.modelIdentifier(), baseSystem,
                        messages == null ? List.of() : messages, outputFormat, schema, model.maxOutputTokens(),
                        model.supportsNativeJsonSchema(), model.supportsJsonMode());
                String jsonInst = Conversations.jsonInstruction(dummy, structuredMode);
                if (!jsonInst.isBlank()) {
                    effectiveSystem = effectiveSystem.isBlank() ? jsonInst : effectiveSystem + "\n\n" + jsonInst;
                }
            }
        }
        return estimateTokens(model.providerCode(), model.modelIdentifier(), effectiveSystem, messages);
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
