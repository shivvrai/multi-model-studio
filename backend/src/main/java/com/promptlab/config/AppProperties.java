package com.promptlab.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.Arrays;
import java.util.List;

/**
 * Everything here comes from environment variables or the gitignored .env file (see .env.example).
 *
 * @param mode           AUTO (LIVE when any provider key is set, DEMO otherwise), LIVE or DEMO
 * @param openaiModels   optional comma-separated model ids; when set, only these OpenAI models are registered
 * @param anthropicModels optional comma-separated model ids; when set, only these Anthropic models are registered
 * @param modelSyncOnStartup ask each provider which models the key can use when the backend starts
 */
@ConfigurationProperties(prefix = "promptlab")
public record AppProperties(
        String mode,
        String openaiApiKey,
        String anthropicApiKey,
        String openaiBaseUrl,
        String anthropicBaseUrl,
        String openaiModels,
        String anthropicModels,
        boolean modelSyncOnStartup,
        boolean seedDemoUsers,
        String demoPassword,
        String corsOrigins,
        boolean exactTokenCount) {

    public AppProperties(
            String mode,
            String openaiApiKey,
            String anthropicApiKey,
            String openaiBaseUrl,
            String anthropicBaseUrl,
            String openaiModels,
            String anthropicModels,
            boolean modelSyncOnStartup,
            boolean seedDemoUsers,
            String demoPassword,
            String corsOrigins) {
        this(mode, openaiApiKey, anthropicApiKey, openaiBaseUrl, anthropicBaseUrl, openaiModels, anthropicModels,
                modelSyncOnStartup, seedDemoUsers, demoPassword, corsOrigins, false);
    }

    /** .env files are often written with quotes or trailing spaces; neither belongs in a key or URL. */
    @ConstructorBinding
    public AppProperties {
        mode = clean(mode);
        openaiApiKey = clean(openaiApiKey);
        anthropicApiKey = clean(anthropicApiKey);
        openaiBaseUrl = clean(openaiBaseUrl);
        anthropicBaseUrl = clean(anthropicBaseUrl);
        openaiModels = clean(openaiModels);
        anthropicModels = clean(anthropicModels);
    }

    static String clean(String v) {
        if (v == null) return null;
        String s = v.trim();
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) s = s.substring(1, s.length() - 1).trim();
        return s;
    }

    public boolean hasOpenAiKey() { return openaiApiKey != null && !openaiApiKey.isBlank(); }
    public boolean hasAnthropicKey() { return anthropicApiKey != null && !anthropicApiKey.isBlank(); }
    public boolean hasAnyKey() { return hasOpenAiKey() || hasAnthropicKey(); }

    public boolean hasKey(String provider) {
        return switch (provider) {
            case "openai" -> hasOpenAiKey();
            case "anthropic" -> hasAnthropicKey();
            default -> false;
        };
    }

    /** The models pinned for a provider in OPENAI_MODELS / ANTHROPIC_MODELS; empty means "everything the key lists". */
    public List<String> pinnedModels(String provider) {
        String raw = switch (provider) {
            case "openai" -> openaiModels;
            case "anthropic" -> anthropicModels;
            default -> null;
        };
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split("[,;\\s]+")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }

    public String openaiBase() {
        return openaiBaseUrl == null || openaiBaseUrl.isBlank() ? "https://api.openai.com/v1" : openaiBaseUrl.trim().replaceAll("/+$", "");
    }

    /** Test helper / compact form used by unit tests that only care about keys and the OpenAI base URL. */
    public static AppProperties of(String mode, String openaiKey, String anthropicKey, String openaiBaseUrl) {
        return new AppProperties(mode, openaiKey, anthropicKey, openaiBaseUrl, null, null, null, false, false, "x", "", false);
    }
}
