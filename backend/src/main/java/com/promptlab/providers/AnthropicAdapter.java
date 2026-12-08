package com.promptlab.providers;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.*;
import com.anthropic.models.messages.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Anthropic Messages API adapter using the official Java SDK (com.anthropic:anthropic-java).
 * SDK retries are disabled so transient 429/502/503 responses are retried under PromptLab's bounded backoff and
 * Retry-After policy before surfacing a failure.
 */
@Component
public class AnthropicAdapter implements ModelAdapter {
    private final AppProperties props;
    private final int maxRetries;
    private final long baseDelayMs;
    private final long maxRetryAfterMs;
    private final ProviderRetries.Sleeper sleeper;
    private volatile AnthropicClient client;

    @Autowired
    public AnthropicAdapter(AppProperties props) {
        this(props, ProviderRetries.DEFAULT_MAX_RETRIES, ProviderRetries.DEFAULT_BASE_DELAY_MS,
                ProviderRetries.DEFAULT_MAX_RETRY_AFTER_MS, Thread::sleep);
    }

    AnthropicAdapter(AppProperties props, int maxRetries, long baseDelayMs, long maxRetryAfterMs,
                     ProviderRetries.Sleeper sleeper) {
        this.props = props;
        this.maxRetries = maxRetries;
        this.baseDelayMs = baseDelayMs;
        this.maxRetryAfterMs = maxRetryAfterMs;
        this.sleeper = sleeper;
    }

    private static String retryAfter(com.anthropic.core.http.Headers headers) {
        if (headers == null) return null;
        return headers.names().stream()
                .filter(n -> n.equalsIgnoreCase("retry-after"))
                .flatMap(n -> headers.values(n).stream())
                .findFirst()
                .orElse(null);
    }

    @Override public String providerCode() { return "anthropic"; }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    client = newClient(props, Duration.ofMinutes(10)); // the gateway enforces the configured per-run timeout
                }
            }
        }
        return client;
    }

    /** One place that builds SDK clients, so ANTHROPIC_BASE_URL is honoured by calls and by model discovery alike. */
    public static AnthropicClient newClient(AppProperties props, Duration timeout) {
        AnthropicOkHttpClient.Builder b = AnthropicOkHttpClient.builder()
                .apiKey(props.anthropicApiKey())
                .maxRetries(0)
                .timeout(timeout);
        if (props.anthropicBaseUrl() != null && !props.anthropicBaseUrl().isBlank()) b.baseUrl(props.anthropicBaseUrl().trim().replaceAll("/+$", ""));
        return b.build();
    }

    @Override
    public ProviderResult execute(ProviderRequest r) {
        if (!props.hasAnthropicKey()) {
            throw new ProviderException(ProviderException.Type.MISSING_CREDENTIALS,
                    "ANTHROPIC_API_KEY is not set on the backend. Set it and restart, or switch to DEMO mode.");
        }
        String mode = structuredMode(r);
        MessageCreateParams params = buildParams(r, mode);
        Message msg = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                msg = client().messages().create(params);
                break;
            } catch (UnauthorizedException | PermissionDeniedException e) {
                throw new ProviderException(ProviderException.Type.AUTHENTICATION, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (RateLimitException e) {
                if (attempt < maxRetries) {
                    ProviderRetries.pause("Anthropic", attempt, retryAfter(e.headers()), baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                    continue;
                }
                throw new ProviderException(ProviderException.Type.RATE_LIMIT, "Anthropic: " + e.getMessage(), 429, e);
            } catch (BadRequestException | NotFoundException | UnprocessableEntityException e) {
                throw new ProviderException(ProviderException.Type.INVALID_REQUEST, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (AnthropicServiceException e) {
                if (attempt < maxRetries && ProviderRetries.isRetryableStatus(e.statusCode())) {
                    ProviderRetries.pause("Anthropic", attempt, retryAfter(e.headers()), baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                    continue;
                }
                ProviderException.Type type = e.statusCode() == 429 ? ProviderException.Type.RATE_LIMIT : ProviderException.Type.PROVIDER_ERROR;
                throw new ProviderException(type, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (AnthropicIoException e) {
                throw new ProviderException(ProviderException.Type.NETWORK, "Could not reach Anthropic: " + e.getMessage(), null, e);
            }
        }
        String stop = msg.stopReason().map(Object::toString).orElse(null);
        if ("refusal".equals(stop)) {
            throw new ProviderException(ProviderException.Type.REFUSAL, "Anthropic declined the request (stop_reason=refusal)", 200, null);
        }
        String text = msg.content().stream()
                .flatMap(b -> b.text().stream())
                .map(TextBlock::text)
                .collect(Collectors.joining());
        Usage u = msg.usage();
        int cacheRead = u.cacheReadInputTokens().orElse(0L).intValue();
        int cacheWrite = u.cacheCreationInputTokens().orElse(0L).intValue();
        TokenUsage usage = new TokenUsage((int) u.inputTokens() + cacheRead + cacheWrite, (int) u.outputTokens(), cacheRead, 0, UsageSource.PROVIDER);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("responseId", msg.id());
        meta.put("returnedModel", msg.model().toString());
        meta.put("stopReason", stop);
        if ("max_tokens".equals(stop)) meta.put("truncated", true);
        if (cacheWrite > 0) meta.put("cacheCreationInputTokens", cacheWrite);
        if ("NATIVE_SCHEMA".equals(mode)) {
            Set<String> moved = new TreeSet<>();
            wireSchema(r.schema(), moved);
            if (!moved.isEmpty()) meta.put("schemaKeywordsCheckedAfterCall", List.copyOf(moved));
        }
        return new ProviderResult(text, usage, mode, meta, false);
    }

    @Override
    public ProviderResult stream(ProviderRequest r, StreamListener listener, CancellationHandle cancel) {
        if (!props.hasAnthropicKey()) {
            throw new ProviderException(ProviderException.Type.MISSING_CREDENTIALS,
                    "ANTHROPIC_API_KEY is not set on the backend. Set it and restart, or switch to DEMO mode.");
        }
        String mode = structuredMode(r);
        MessageCreateParams params = buildParams(r, mode);
        long startNanos = System.nanoTime();
        StringBuilder sb = new StringBuilder();
        boolean gotFirstToken = false;
        Integer ttftMs = null;
        String responseId = null, returnedModel = null, stop = null;
        long inputTokens = 0, outputTokens = 0, cacheRead = 0, cacheWrite = 0;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (cancel != null && cancel.isCancelled()) {
                throw new ProviderException(ProviderException.Type.TIMEOUT, "Anthropic call was cancelled");
            }
            try (StreamResponse<RawMessageStreamEvent> stream = client().messages().createStreaming(params)) {
                if (cancel != null) cancel.register(stream);
                for (RawMessageStreamEvent ev : stream) {
                    if (cancel != null && cancel.isCancelled()) {
                        throw new ProviderException(ProviderException.Type.TIMEOUT, "Anthropic call was cancelled");
                    }
                    if (ev.isMessageStart()) {
                        Message msg = ev.asMessageStart().message();
                        responseId = msg.id();
                        returnedModel = msg.model().toString();
                        Usage u = msg.usage();
                        inputTokens = u.inputTokens();
                        outputTokens = u.outputTokens();
                        cacheRead = u.cacheReadInputTokens().orElse(0L);
                        cacheWrite = u.cacheCreationInputTokens().orElse(0L);
                    } else if (ev.isContentBlockDelta()) {
                        RawContentBlockDelta delta = ev.asContentBlockDelta().delta();
                        if (delta.isText()) {
                            String piece = delta.asText().text();
                            if (!piece.isEmpty()) {
                                if (!gotFirstToken) {
                                    gotFirstToken = true;
                                    ttftMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
                                    listener.onFirstToken(ttftMs);
                                }
                                sb.append(piece);
                                listener.onDelta(piece);
                            }
                        }
                    } else if (ev.isMessageDelta()) {
                        RawMessageDeltaEvent md = ev.asMessageDelta();
                        stop = md.delta().stopReason().map(Object::toString).orElse(stop);
                        MessageDeltaUsage du = md.usage();
                        outputTokens = du.outputTokens();
                        if (du.inputTokens().isPresent()) inputTokens = du.inputTokens().get();
                        if (du.cacheReadInputTokens().isPresent()) cacheRead = du.cacheReadInputTokens().get();
                        if (du.cacheCreationInputTokens().isPresent()) cacheWrite = du.cacheCreationInputTokens().get();
                    }
                }
                break;
            } catch (ProviderException pe) {
                throw pe;
            } catch (UnauthorizedException | PermissionDeniedException e) {
                throw new ProviderException(ProviderException.Type.AUTHENTICATION, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (RateLimitException e) {
                if (!gotFirstToken && attempt < maxRetries && (cancel == null || !cancel.isCancelled())) {
                    ProviderRetries.pause("Anthropic", attempt, retryAfter(e.headers()), baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                    continue;
                }
                throw new ProviderException(ProviderException.Type.RATE_LIMIT, "Anthropic: " + e.getMessage(), 429, e);
            } catch (BadRequestException | NotFoundException | UnprocessableEntityException e) {
                throw new ProviderException(ProviderException.Type.INVALID_REQUEST, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (AnthropicServiceException e) {
                if (!gotFirstToken && attempt < maxRetries && ProviderRetries.isRetryableStatus(e.statusCode())
                        && (cancel == null || !cancel.isCancelled())) {
                    ProviderRetries.pause("Anthropic", attempt, retryAfter(e.headers()), baseDelayMs, maxRetryAfterMs, Clock.systemUTC(), sleeper);
                    continue;
                }
                ProviderException.Type type = e.statusCode() == 429 ? ProviderException.Type.RATE_LIMIT : ProviderException.Type.PROVIDER_ERROR;
                throw new ProviderException(type, "Anthropic: " + e.getMessage(), e.statusCode(), e);
            } catch (AnthropicIoException e) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new ProviderException(ProviderException.Type.TIMEOUT, "Anthropic call was cancelled", null, e);
                }
                throw new ProviderException(ProviderException.Type.NETWORK, "Could not reach Anthropic: " + e.getMessage(), null, e);
            } catch (RuntimeException e) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new ProviderException(ProviderException.Type.TIMEOUT, "Anthropic call was cancelled", null, e);
                }
                throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "Anthropic stream failed: " + e.getMessage(), null, e);
            }
        }

        if ("refusal".equals(stop)) {
            throw new ProviderException(ProviderException.Type.REFUSAL, "Anthropic declined the request (stop_reason=refusal)", 200, null);
        }
        TokenUsage usage = new TokenUsage((int) (inputTokens + cacheRead + cacheWrite), (int) outputTokens, (int) cacheRead, 0, UsageSource.PROVIDER);
        Map<String, Object> meta = new LinkedHashMap<>();
        if (responseId != null) meta.put("responseId", responseId);
        if (returnedModel != null) meta.put("returnedModel", returnedModel);
        if (stop != null) meta.put("stopReason", stop);
        if ("max_tokens".equals(stop)) meta.put("truncated", true);
        if (cacheWrite > 0) meta.put("cacheCreationInputTokens", (int) cacheWrite);
        if (ttftMs != null) meta.put("ttftMs", ttftMs);
        if ("NATIVE_SCHEMA".equals(mode)) {
            Set<String> moved = new TreeSet<>();
            wireSchema(r.schema(), moved);
            if (!moved.isEmpty()) meta.put("schemaKeywordsCheckedAfterCall", List.copyOf(moved));
        }
        return new ProviderResult(sb.toString(), usage, mode, meta, false);
    }

    MessageCreateParams buildParams(ProviderRequest r, String mode) {
        String system = Objects.requireNonNullElse(r.system(), "");
        if (r.wantsJson() && !"NATIVE_SCHEMA".equals(mode)) {
            system = (system.isBlank() ? "" : system + "\n\n") + Conversations.jsonInstruction(r, mode);
        }
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(r.modelIdentifier())
                .maxTokens(r.maxOutputTokens());
        if (!system.isBlank()) b.system(system);
        for (ChatMessage m : Conversations.normalize(r.messages())) {
            if (m.role().equals("assistant")) b.addAssistantMessage(m.content());
            else b.addUserMessage(m.content());
        }
        OutputConfig.Builder oc = OutputConfig.builder();
        boolean useOutputConfig = false;
        if (r.effort() != null) {
            // only set when the model reported effort support during discovery (see ModelDiscoveryService)
            oc.effort(OutputConfig.Effort.of(r.effort().toLowerCase(Locale.ROOT)));
            useOutputConfig = true;
        }
        if ("NATIVE_SCHEMA".equals(mode)) {
            JsonOutputFormat.Schema.Builder sb = JsonOutputFormat.Schema.builder();
            wireSchema(r.schema(), null).fields().forEachRemaining(e -> sb.putAdditionalProperty(e.getKey(), toJsonValue(e.getValue())));
            oc.format(JsonOutputFormat.builder().schema(sb.build()).build());
            useOutputConfig = true;
        }
        if (useOutputConfig) b.outputConfig(oc.build());
        return b.build();
    }

    static String structuredMode(ProviderRequest r) {
        if (!r.wantsJson()) return "NONE";
        if (r.schema() != null && r.supportsNativeJsonSchema()) return "NATIVE_SCHEMA";
        return "PROMPT_ONLY"; // Anthropic has no schemaless JSON mode
    }

    /** Keywords the Messages API rejects in output_config.format schemas (it answers 400). */
    static final List<String> UNSUPPORTED = List.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
            "minLength", "maxLength", "maxItems", "uniqueItems", "minProperties", "maxProperties", "patternProperties");

    /**
     * Copy of a user schema that the Messages API accepts for structured outputs: unsupported constraints are removed and
     * written into the field's description (the model still sees them), minItems above 1 becomes 1, oneOf becomes anyOf,
     * and every object gets additionalProperties=false. PromptLab still validates the response against the ORIGINAL
     * schema, so the dropped constraints are enforced after the call. See
     * https://platform.claude.com/docs/en/build-with-claude/structured-outputs#json-schema-limitations
     *
     * @param moved receives the moved keywords (may be null)
     */
    public static JsonNode wireSchema(JsonNode schema, Set<String> moved) {
        if (schema == null || !schema.isObject()) return schema;
        ObjectNode out = schema.deepCopy();
        out.remove("$schema");
        out.remove("$id");
        adapt(out, moved == null ? new TreeSet<>() : moved);
        return out;
    }

    private static void adapt(ObjectNode n, Set<String> moved) {
        List<String> notes = new ArrayList<>();
        for (String k : UNSUPPORTED) {
            if (n.has(k)) {
                notes.add(k + ": " + n.get(k));
                n.remove(k);
                moved.add(k);
            }
        }
        if (n.path("minItems").canConvertToInt() && n.path("minItems").asInt() > 1) {
            notes.add("minItems: " + n.get("minItems"));
            n.put("minItems", 1);
            moved.add("minItems");
        }
        if (n.has("oneOf") && !n.has("anyOf")) {
            n.set("anyOf", n.remove("oneOf"));
            moved.add("oneOf");
        }
        boolean isObject = n.has("properties") || "object".equals(n.path("type").asText())
                || (n.path("type").isArray() && n.path("type").toString().contains("\"object\""));
        if (isObject) {
            if (n.has("additionalProperties") && !n.path("additionalProperties").isBoolean()) moved.add("additionalProperties");
            n.put("additionalProperties", false);
        }
        if (!notes.isEmpty()) {
            String d = n.path("description").asText("");
            n.put("description", (d.isBlank() ? "" : d + " ") + "{" + String.join(", ", notes) + "}");
        }
        for (String child : List.of("properties", "$defs", "definitions")) {
            if (n.path(child).isObject()) n.path(child).fields().forEachRemaining(e -> { if (e.getValue().isObject()) adapt((ObjectNode) e.getValue(), moved); });
        }
        if (n.path("items").isObject()) adapt((ObjectNode) n.get("items"), moved);
        for (String list : List.of("anyOf", "allOf", "prefixItems")) {
            if (n.path(list).isArray()) n.path(list).forEach(e -> { if (e.isObject()) adapt((ObjectNode) e, moved); });
        }
    }

    private static JsonValue toJsonValue(JsonNode node) {
        try {
            return JsonValue.from(Jsons.MAPPER.treeToValue(node, Object.class));
        } catch (Exception e) {
            throw new ProviderException(ProviderException.Type.INVALID_REQUEST, "Schema could not be converted", null, e);
        }
    }
}
