package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Chat Completions adapter (POST /v1/chat/completions) over java.net.http.
 * Structured output: response_format json_schema when the model supports it, json_object otherwise.
 */
@Component
public class OpenAiAdapter implements ModelAdapter {
    private final AppProperties props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final int maxRetries;
    private final long baseDelayMs;
    private final long maxRetryAfterMs;
    private final ProviderRetries.Sleeper sleeper;

    @Autowired
    public OpenAiAdapter(AppProperties props) {
        this(props, ProviderRetries.DEFAULT_MAX_RETRIES, ProviderRetries.DEFAULT_BASE_DELAY_MS,
                ProviderRetries.DEFAULT_MAX_RETRY_AFTER_MS, Thread::sleep);
    }

    OpenAiAdapter(AppProperties props, int maxRetries, long baseDelayMs, long maxRetryAfterMs,
                  ProviderRetries.Sleeper sleeper) {
        this.props = props;
        this.maxRetries = maxRetries;
        this.baseDelayMs = baseDelayMs;
        this.maxRetryAfterMs = maxRetryAfterMs;
        this.sleeper = sleeper;
    }

    @Override public String providerCode() { return "openai"; }

    @Override
    public ProviderResult execute(ProviderRequest r) {
        if (!props.hasOpenAiKey()) {
            throw new ProviderException(ProviderException.Type.MISSING_CREDENTIALS,
                    "OPENAI_API_KEY is not set on the backend. Set it and restart, or switch to DEMO mode.");
        }
        ObjectNode body = buildBody(r);
        HttpRequest req = HttpRequest.newBuilder(URI.create(props.openaiBase() + "/chat/completions"))
                .timeout(Duration.ofMinutes(10)) // the gateway enforces the configured per-run timeout
                .header("Authorization", "Bearer " + props.openaiApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Jsons.write(body)))
                .build();
        HttpResponse<String> res = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofString());
            } catch (HttpTimeoutException e) {
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI request timed out", null, e);
            } catch (IOException e) {
                throw new ProviderException(ProviderException.Type.NETWORK, "Could not reach OpenAI: " + e.getMessage(), null, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled", null, e);
            }
            if (attempt < maxRetries && ProviderRetries.isRetryableStatus(res.statusCode())) {
                String retryAfter = res.headers().firstValue("retry-after").orElse(null);
                ProviderRetries.pause("OpenAI", attempt, retryAfter, baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                continue;
            }
            break;
        }
        return parse(r, res.statusCode(), res.body(), structuredMode(r));
    }

    ObjectNode buildBody(ProviderRequest r) {
        ObjectNode body = Jsons.MAPPER.createObjectNode();
        body.put("model", r.modelIdentifier());
        ArrayNode msgs = body.putArray("messages");
        String system = r.system() == null ? "" : r.system();
        String mode = structuredMode(r);
        if (r.wantsJson()) system = (system.isBlank() ? "" : system + "\n\n") + Conversations.jsonInstruction(r, mode);
        if (!system.isBlank()) msgs.addObject().put("role", "system").put("content", system);
        for (ChatMessage m : Conversations.normalize(r.messages())) msgs.addObject().put("role", m.role()).put("content", m.content());
        body.put("max_completion_tokens", r.maxOutputTokens());
        if ("NATIVE_SCHEMA".equals(mode)) {
            ObjectNode rf = body.putObject("response_format");
            rf.put("type", "json_schema");
            ObjectNode js = rf.putObject("json_schema");
            js.put("name", "promptlab_output");
            // strict=false: user schemas need not meet OpenAI's strict-mode subset; we validate server-side anyway
            js.put("strict", false);
            js.set("schema", r.schema());
        } else if ("JSON_MODE".equals(mode)) {
            body.putObject("response_format").put("type", "json_object");
        }
        return body;
    }

    static String structuredMode(ProviderRequest r) {
        if (!r.wantsJson()) return "NONE";
        if (r.schema() != null && r.supportsNativeJsonSchema()) return "NATIVE_SCHEMA";
        if (r.supportsJsonMode()) return "JSON_MODE";
        return "PROMPT_ONLY";
    }

    ProviderResult parse(ProviderRequest r, int status, String raw, String mode) {
        JsonNode json;
        try {
            json = Jsons.MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI returned HTTP " + status + " with a non-JSON body", status, e);
        }
        if (status >= 400) {
            String msg = json.path("error").path("message").asText("HTTP " + status);
            throw new ProviderException(mapStatus(status), "OpenAI: " + msg, status, null);
        }
        JsonNode choice = json.path("choices").path(0);
        JsonNode message = choice.path("message");
        if (message.hasNonNull("refusal") && !message.path("refusal").asText().isBlank()) {
            throw new ProviderException(ProviderException.Type.REFUSAL, "OpenAI refused: " + message.path("refusal").asText(), status, null);
        }
        String text = message.path("content").isNull() ? "" : message.path("content").asText("");
        JsonNode u = json.path("usage");
        TokenUsage usage;
        if (u.isObject() && u.has("prompt_tokens")) {
            usage = new TokenUsage(u.path("prompt_tokens").asInt(), u.path("completion_tokens").asInt(),
                    u.path("prompt_tokens_details").path("cached_tokens").asInt(0),
                    u.path("completion_tokens_details").path("reasoning_tokens").asInt(0), UsageSource.PROVIDER);
        } else {
            usage = estimate(r, text);
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("responseId", json.path("id").asText(null));
        meta.put("returnedModel", json.path("model").asText(null));
        meta.put("finishReason", choice.path("finish_reason").asText(null));
        if (json.has("system_fingerprint")) meta.put("systemFingerprint", json.path("system_fingerprint").asText(null));
        if ("length".equals(choice.path("finish_reason").asText())) meta.put("truncated", true);
        return new ProviderResult(text, usage, mode, meta, false);
    }

    static TokenUsage estimate(ProviderRequest r, String output) {
        StringBuilder sb = new StringBuilder(r.system() == null ? "" : r.system());
        if (r.wantsJson()) sb.append(Conversations.jsonInstruction(r, structuredMode(r))); // the schema text is input too
        r.messages().forEach(m -> sb.append(m.content()));
        return new TokenUsage(TokenUsage.estimateTokens(sb.toString()), TokenUsage.estimateTokens(output), 0, 0, UsageSource.ESTIMATED);
    }

    static ProviderException.Type mapStatus(int status) {
        return switch (status) {
            case 401, 403 -> ProviderException.Type.AUTHENTICATION;
            case 408 -> ProviderException.Type.TIMEOUT;
            case 429 -> ProviderException.Type.RATE_LIMIT;
            case 400, 404, 409, 413, 422 -> ProviderException.Type.INVALID_REQUEST;
            default -> ProviderException.Type.PROVIDER_ERROR;
        };
    }

    List<ChatMessage> visibleForTest(ProviderRequest r) { return Conversations.normalize(r.messages()); }
}
