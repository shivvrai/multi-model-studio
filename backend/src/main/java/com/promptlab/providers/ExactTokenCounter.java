package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import com.promptlab.models.ModelInfo;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Labels pre-run input token estimates by provider ({@code "exact"} vs {@code "estimate (±15%)"}) and, when explicitly
 * enabled via {@code PROMPTLAB_EXACT_TOKEN_COUNT=true} in LIVE mode outside tests, calls Anthropic's
 * {@code /v1/messages/count_tokens} or Gemini's {@code :countTokens} with a 2 s timeout and hash cache.
 */
@Service
public class ExactTokenCounter {
    public static final String BASIS_EXACT = "exact";
    public static final String BASIS_ESTIMATE = "estimate (±15%)";
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final int MAX_CACHE = 512;

    public record Result(int tokens, String basis) {}

    private final AppProperties props;
    private final Environment env;
    private final HttpClient http;
    private final Map<String, Integer> cache = new ConcurrentHashMap<>();

    public ExactTokenCounter(AppProperties props, Environment env) {
        this.props = props;
        this.env = env;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    public Result countInputTokens(ModelInfo model, String effectiveSystem, List<ChatMessage> messages,
                                   String outputFormat, JsonNode schema, boolean demo) {
        int localCount = TokenUsage.estimateRequestTokens(model, effectiveSystem, messages, outputFormat, schema);
        if (isTrueOpenAiModel(model, props)) {
            return new Result(localCount, BASIS_EXACT);
        }
        if (!demo && props.exactTokenCount() && !isTestProfile()) {
            Integer remote = tryRemoteExactCount(model, effectiveSystem, messages, outputFormat, schema);
            if (remote != null && remote > 0) {
                return new Result(remote, BASIS_EXACT);
            }
        }
        return new Result(localCount, BASIS_ESTIMATE);
    }

    /**
     * OpenAI BPE is only exact for OpenAI's own API models; Gemini or custom OpenAI-compatible proxies share
     * providerCode="openai" cleanly but have different tokenizers, so they are labelled "estimate (±15%)".
     */
    public static boolean isTrueOpenAiModel(ModelInfo model, AppProperties props) {
        if (model == null || !"openai".equalsIgnoreCase(model.providerCode())) return false;
        String base = props == null ? "https://api.openai.com/v1" : props.openaiBase();
        try {
            String host = URI.create(base).getHost();
            if (host == null || !host.toLowerCase(Locale.ROOT).endsWith("openai.com")) return false;
        } catch (Exception e) {
            return false;
        }
        String id = model.modelIdentifier() == null ? "" : model.modelIdentifier().trim().toLowerCase(Locale.ROOT);
        return !(id.startsWith("models/") || id.contains("gemini") || id.contains("claude")
                || id.contains("llama") || id.contains("mistral") || id.contains("qwen") || id.contains("deepseek"));
    }

    private boolean isTestProfile() {
        return env != null && env.acceptsProfiles(Profiles.of("test"));
    }

    private Integer tryRemoteExactCount(ModelInfo model, String system, List<ChatMessage> messages,
                                        String outputFormat, JsonNode schema) {
        String key = sha256(model.providerCode() + "|" + model.modelIdentifier() + "|" + system
                + "|" + outputFormat + "|" + (schema == null ? "" : schema.toString())
                + "|" + Jsons.write(messages));
        Integer cached = cache.get(key);
        if (cached != null) return cached;

        Integer count = null;
        try {
            if ("anthropic".equalsIgnoreCase(model.providerCode()) && props.hasAnthropicKey()) {
                count = countAnthropic(model, system, messages, outputFormat, schema);
            } else if (isGeminiModel(model, props) && props.hasOpenAiKey()) {
                count = countGemini(model, system, messages, outputFormat, schema);
            }
        } catch (Exception ignored) {
            // silently fall back to local BPE estimate
        }
        if (count != null && count > 0) {
            if (cache.size() >= MAX_CACHE) cache.clear();
            cache.put(key, count);
        }
        return count;
    }

    private static boolean isGeminiModel(ModelInfo model, AppProperties props) {
        String id = model.modelIdentifier() == null ? "" : model.modelIdentifier().trim().toLowerCase(Locale.ROOT);
        if ("gemini".equalsIgnoreCase(model.providerCode()) || id.startsWith("models/gemini") || id.startsWith("gemini-")) {
            return true;
        }
        String base = props.openaiBase().toLowerCase(Locale.ROOT);
        return base.contains("generativelanguage.googleapis.com");
    }

    private Integer countAnthropic(ModelInfo model, String system, List<ChatMessage> messages,
                                   String outputFormat, JsonNode schema) throws Exception {
        String base = props.anthropicBaseUrl() != null && !props.anthropicBaseUrl().isBlank()
                ? props.anthropicBaseUrl().trim().replaceAll("/+$", "")
                : "https://api.anthropic.com";
        ObjectNode body = Jsons.MAPPER.createObjectNode();
        body.put("model", model.modelIdentifier());
        String effSys = effectiveSystemWithJson(model, system, outputFormat, schema);
        if (!effSys.isBlank()) body.put("system", effSys);
        ArrayNode arr = body.putArray("messages");
        for (ChatMessage m : Conversations.normalize(messages)) {
            arr.addObject().put("role", m.role()).put("content", m.content());
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/v1/messages/count_tokens"))
                .timeout(TIMEOUT)
                .header("x-api-key", props.anthropicApiKey())
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Jsons.write(body)))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() < 200 || res.statusCode() >= 300) return null;
        JsonNode root = Jsons.MAPPER.readTree(res.body());
        return root.hasNonNull("input_tokens") ? root.path("input_tokens").asInt() : null;
    }

    private Integer countGemini(ModelInfo model, String system, List<ChatMessage> messages,
                                String outputFormat, JsonNode schema) throws Exception {
        URI openAiUri = URI.create(props.openaiBase());
        String schemeHost = openAiUri.getScheme() + "://" + openAiUri.getAuthority();
        String rawId = model.modelIdentifier().trim();
        String modelPath = rawId.startsWith("models/") ? rawId : "models/" + rawId;
        String url = schemeHost + "/v1beta/" + modelPath + ":countTokens";

        ObjectNode body = Jsons.MAPPER.createObjectNode();
        String effSys = effectiveSystemWithJson(model, system, outputFormat, schema);
        if (!effSys.isBlank()) {
            ObjectNode sysInst = body.putObject("systemInstruction");
            sysInst.putArray("parts").addObject().put("text", effSys);
        }
        ArrayNode contents = body.putArray("contents");
        for (ChatMessage m : Conversations.normalize(messages)) {
            ObjectNode c = contents.addObject();
            c.put("role", "assistant".equals(m.role()) ? "model" : "user");
            c.putArray("parts").addObject().put("text", m.content());
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(TIMEOUT)
                .header("x-goog-api-key", props.openaiApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Jsons.write(body)))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() < 200 || res.statusCode() >= 300) return null;
        JsonNode root = Jsons.MAPPER.readTree(res.body());
        return root.hasNonNull("totalTokens") ? root.path("totalTokens").asInt() : null;
    }

    private static String effectiveSystemWithJson(ModelInfo model, String system, String outputFormat, JsonNode schema) {
        String s = system == null ? "" : system;
        if (!"JSON".equalsIgnoreCase(outputFormat)) return s;
        String structuredMode = schema != null && !schema.isNull() && model.supportsNativeJsonSchema()
                ? "NATIVE_SCHEMA"
                : (model.supportsJsonMode() ? "JSON_MODE" : "PROMPT_ONLY");
        if (!"NATIVE_SCHEMA".equals(structuredMode)) {
            ProviderRequest dummy = new ProviderRequest(model.providerCode(), model.modelIdentifier(), s, List.of(),
                    outputFormat, schema, model.maxOutputTokens(), model.supportsNativeJsonSchema(), model.supportsJsonMode());
            String inst = Conversations.jsonInstruction(dummy, structuredMode);
            if (!inst.isBlank()) s = s.isBlank() ? inst : s + "\n\n" + inst;
        }
        return s;
    }

    private static String sha256(String raw) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }
}
