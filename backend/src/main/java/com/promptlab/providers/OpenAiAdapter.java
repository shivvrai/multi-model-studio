package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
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
        HttpRequest req = buildHttpRequest(body);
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

    @Override
    public ProviderResult stream(ProviderRequest r, StreamListener listener, CancellationHandle cancel) {
        if (!props.hasOpenAiKey()) {
            throw new ProviderException(ProviderException.Type.MISSING_CREDENTIALS,
                    "OPENAI_API_KEY is not set on the backend. Set it and restart, or switch to DEMO mode.");
        }
        String mode = structuredMode(r);
        ObjectNode body = buildBody(r);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        HttpRequest req = buildHttpRequest(body);

        long startNanos = System.nanoTime();
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (cancel != null && cancel.isCancelled()) {
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled");
            }
            HttpResponse<InputStream> res;
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException e) {
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI request timed out", null, e);
            } catch (IOException e) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled", null, e);
                }
                throw new ProviderException(ProviderException.Type.NETWORK, "Could not reach OpenAI: " + e.getMessage(), null, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled", null, e);
            }

            if (res.statusCode() >= 400) {
                String rawErr;
                try (InputStream errStream = res.body()) {
                    rawErr = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    rawErr = "";
                }
                if (attempt < maxRetries && ProviderRetries.isRetryableStatus(res.statusCode())
                        && (cancel == null || !cancel.isCancelled())) {
                    String retryAfter = res.headers().firstValue("retry-after").orElse(null);
                    ProviderRetries.pause("OpenAI", attempt, retryAfter, baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                    continue;
                }
                throw parseErrorStatus(res.statusCode(), rawErr);
            }

            // Live SSE stream started; never retry once streaming begins (retries happen only before first token)
            InputStream streamBody = res.body();
            if (cancel != null) cancel.register(streamBody);
            return consumeSse(r, mode, streamBody, startNanos, listener, cancel);
        }
        throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI streaming failed unexpectedly");
    }

    private HttpRequest buildHttpRequest(ObjectNode body) {
        return HttpRequest.newBuilder(URI.create(props.openaiBase() + "/chat/completions"))
                .timeout(Duration.ofMinutes(10)) // the gateway enforces the configured per-run timeout
                .header("Authorization", "Bearer " + props.openaiApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Jsons.write(body)))
                .build();
    }

    private ProviderResult consumeSse(ProviderRequest r, String mode, InputStream streamBody, long startNanos,
                                    StreamListener listener, CancellationHandle cancel) {
        StringBuilder sb = new StringBuilder();
        String responseId = null, returnedModel = null, finishReason = null, systemFingerprint = null;
        JsonNode finalUsage = null;
        Integer ttftMs = null;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(streamBody, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled");
                }
                if (!line.startsWith("data:")) continue;
                String payload = line.substring(5).trim();
                if (payload.isEmpty()) continue;
                if ("[DONE]".equals(payload)) break;

                JsonNode chunk;
                try {
                    chunk = Jsons.MAPPER.readTree(payload);
                } catch (Exception ignored) {
                    continue;
                }
                if (chunk.hasNonNull("error")) {
                    String msg = chunk.path("error").path("message").asText("OpenAI stream error");
                    int code = chunk.path("error").path("code").asInt(500);
                    throw new ProviderException(mapStatus(code >= 400 ? code : 500), "OpenAI: " + msg, code >= 400 ? code : null, null);
                }
                if (responseId == null && chunk.hasNonNull("id")) responseId = chunk.path("id").asText(null);
                if (returnedModel == null && chunk.hasNonNull("model")) returnedModel = chunk.path("model").asText(null);
                if (systemFingerprint == null && chunk.hasNonNull("system_fingerprint")) {
                    systemFingerprint = chunk.path("system_fingerprint").asText(null);
                }
                if (chunk.hasNonNull("usage") && chunk.path("usage").isObject() && chunk.path("usage").has("prompt_tokens")) {
                    finalUsage = chunk.path("usage");
                }
                JsonNode choice = chunk.path("choices").path(0);
                if (!choice.isMissingNode()) {
                    if (choice.hasNonNull("finish_reason")) {
                        finishReason = choice.path("finish_reason").asText(null);
                    }
                    JsonNode delta = choice.path("delta");
                    if (delta.hasNonNull("refusal") && !delta.path("refusal").asText().isBlank()) {
                        throw new ProviderException(ProviderException.Type.REFUSAL,
                                "OpenAI refused: " + delta.path("refusal").asText(), 200, null);
                    }
                    JsonNode contentNode = delta.path("content");
                    if (!contentNode.isMissingNode() && !contentNode.isNull()) {
                        String piece = contentNode.asText();
                        if (!piece.isEmpty()) {
                            if (ttftMs == null) {
                                ttftMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
                                listener.onFirstToken(ttftMs);
                            }
                            sb.append(piece);
                            listener.onDelta(piece);
                        }
                    }
                }
            }
        } catch (ProviderException pe) {
            throw pe;
        } catch (IOException e) {
            if (cancel != null && cancel.isCancelled()) {
                throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled", null, e);
            }
            throw new ProviderException(ProviderException.Type.NETWORK, "OpenAI stream interrupted: " + e.getMessage(), null, e);
        }

        if (cancel != null && cancel.isCancelled()) {
            throw new ProviderException(ProviderException.Type.TIMEOUT, "OpenAI call was cancelled");
        }
        String text = sb.toString();
        TokenUsage usage = finalUsage != null ? toUsage(finalUsage) : estimate(r, text);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("responseId", responseId);
        meta.put("returnedModel", returnedModel);
        meta.put("finishReason", finishReason);
        if (systemFingerprint != null) meta.put("systemFingerprint", systemFingerprint);
        if ("length".equals(finishReason)) meta.put("truncated", true);
        if (ttftMs != null) meta.put("ttftMs", ttftMs);
        return new ProviderResult(text, usage, mode, meta, false);
    }

    private ProviderException parseErrorStatus(int status, String raw) {
        try {
            JsonNode json = Jsons.MAPPER.readTree(raw);
            return new ProviderException(mapStatus(status), "OpenAI: " + extractErrorMessage(status, json), status, null);
        } catch (Exception e) {
            return new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI returned HTTP " + status + " with a non-JSON body", status, e);
        }
    }

    private static String extractErrorMessage(int status, JsonNode json) {
        JsonNode root = json.isArray() && !json.isEmpty() ? json.path(0) : json;
        String msg = root.path("error").path("message").asText("");
        if (msg.isBlank()) msg = root.path("message").asText("");
        return msg.isBlank() ? "HTTP " + status : msg;
    }

    private static TokenUsage toUsage(JsonNode u) {
        return new TokenUsage(u.path("prompt_tokens").asInt(), u.path("completion_tokens").asInt(),
                u.path("prompt_tokens_details").path("cached_tokens").asInt(0),
                u.path("completion_tokens_details").path("reasoning_tokens").asInt(0), UsageSource.PROVIDER);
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
        if (status >= 400) {
            throw parseErrorStatus(status, raw);
        }
        JsonNode json;
        try {
            json = Jsons.MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI returned HTTP " + status + " with a non-JSON body", status, e);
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
