package com.promptlab.experiments;

import com.promptlab.common.ApiException;
import com.promptlab.models.ModelInfo;

import java.util.Locale;

/**
 * Controls answer verbosity and cost ceiling:
 * <ul>
 *   <li>LOW (Brief): system instruction + 600-token safety cap (prose)</li>
 *   <li>MEDIUM (Balanced, default): no extra instruction + 1500-token safety cap (prose)</li>
 *   <li>HIGH (Detailed): thorough step-by-step instruction + full model/workspace cap</li>
 * </ul>
 * JSON responses are never capped by LOW/MEDIUM limits so valid JSON is never truncated mid-document.
 */
public enum ResponseDetail {
    LOW(150, 600),
    MEDIUM(400, 1500),
    HIGH(1000, Integer.MAX_VALUE);

    public static final int REASONING_ALLOWANCE_TOKENS = 1500;
    public static final String LOW_SYSTEM_LINE = "Answer briefly, in at most about 120 words.";
    public static final String HIGH_SYSTEM_LINE = "Give a thorough, step-by-step answer.";
    public static final String LOW_JSON_SYSTEM_LINE = "Keep string values concise.";

    private final int defaultOutputTokens;
    private final int maxTextWindowTokens;

    ResponseDetail(int defaultOutputTokens, int maxTextWindowTokens) {
        this.defaultOutputTokens = defaultOutputTokens;
        this.maxTextWindowTokens = maxTextWindowTokens;
    }

    public int defaultOutputTokens() { return defaultOutputTokens; }
    public int maxTextWindowTokens() { return maxTextWindowTokens; }

    public static ResponseDetail parse(String raw) {
        if (raw == null || raw.isBlank()) return MEDIUM;
        try {
            return ResponseDetail.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown responseDetail '" + raw + "'. Use LOW, MEDIUM, or HIGH");
        }
    }

    /** Optional system instruction added according to detail mode and output format. */
    public static String systemLine(ResponseDetail mode, String outputFormat) {
        ResponseDetail m = mode == null ? MEDIUM : mode;
        boolean json = "JSON".equalsIgnoreCase(outputFormat);
        if (json) {
            return m == LOW ? LOW_JSON_SYSTEM_LINE : null;
        }
        return switch (m) {
            case LOW -> LOW_SYSTEM_LINE;
            case MEDIUM -> null;
            case HIGH -> HIGH_SYSTEM_LINE;
        };
    }

    public static String effectiveSystem(String baseSystem, ResponseDetail mode, String outputFormat) {
        String base = baseSystem == null ? "" : baseSystem;
        String extra = systemLine(mode, outputFormat);
        if (extra == null || extra.isBlank()) return base;
        return base.isBlank() ? extra : base + "\n\n" + extra;
    }

    public static boolean isThinkingModel(ModelInfo model, boolean hasHistoricalReasoning) {
        if (hasHistoricalReasoning) return true;
        if (model == null) return false;
        if (model.supportsEffort()) return true;
        return isThinkingIdentifier(model.modelIdentifier());
    }

    public static boolean isThinkingIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) return false;
        String id = identifier.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("models/")) id = id.substring("models/".length());
        return id.startsWith("o1")
                || id.startsWith("o3")
                || id.startsWith("o4")
                || id.startsWith("gemini-2.5")
                || id.startsWith("gemini-3")
                || id.startsWith("claude-3-7")
                || id.contains("deepseek-r1");
    }

    /**
     * Computes the output token ceiling for a run or estimate.
     * JSON output is never capped by LOW/MEDIUM; thinking models receive an extra reasoning allowance.
     */
    public static int computeMaxOutputTokens(ResponseDetail mode, String outputFormat, int modelMax, int workspaceMax,
                                             boolean isThinkingModel, int reasoningAllowance) {
        ResponseDetail m = mode == null ? MEDIUM : mode;
        int baseCap = Math.max(1, Math.min(modelMax, workspaceMax));
        if ("JSON".equalsIgnoreCase(outputFormat) || m == HIGH) {
            return baseCap;
        }
        int window = m.maxTextWindowTokens();
        int cap = isThinkingModel ? window + Math.max(0, reasoningAllowance) : window;
        return Math.max(1, Math.min(baseCap, cap));
    }
}
