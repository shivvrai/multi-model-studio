package com.promptlab.finance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.budgets.BudgetService;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.common.SseStreams;
import com.promptlab.experiments.ResponseDetail;
import com.promptlab.finance.FinanceModels.*;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.models.Pricing;
import com.promptlab.prompts.PromptService;
import com.promptlab.prompts.PromptVariable;
import com.promptlab.providers.*;
import com.promptlab.usage.CostCalculator;
import com.promptlab.usage.UsageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Consumer Ask chat service backed by user-scoped bitemporal finance facts, Java BigDecimal calculations,
 * grounded context assembly, post-answer number verification, async memory extraction, and SSE streaming.
 */
@Service
public class FinanceChatService {
    private static final Logger log = LoggerFactory.getLogger(FinanceChatService.class);
    private static final Pattern CITATION_TAG = Pattern.compile("\\[(F|C)(\\d+)]");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("d MMM");
    private static final TypeReference<List<Citation>> CITATIONS_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final PromptService prompts;
    private final ModelRegistryService models;
    private final SettingsService settings;
    private final ProviderGateway gateway;
    private final FinanceProfileService profile;
    private final FinanceMemoryService memory;
    private final JsonValidationService json;
    private final UsageService usage;
    private final BudgetService budgets;
    private final ExecutorService executor;

    public FinanceChatService(JdbcClient jdbc, PromptService prompts, ModelRegistryService models,
                              SettingsService settings, ProviderGateway gateway, FinanceProfileService profile,
                              FinanceMemoryService memory, JsonValidationService json, UsageService usage,
                              BudgetService budgets, ExecutorService modelCallExecutor) {
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.models = models;
        this.settings = settings;
        this.gateway = gateway;
        this.profile = profile;
        this.memory = memory;
        this.json = json;
        this.usage = usage;
        this.budgets = budgets;
        this.executor = modelCallExecutor;
    }

    // ------------------------------------------------------------------ Requests & Responses

    public record StartRequest(Long promptId, Long modelId, Map<String, String> values, String responseDetail, String title) {}

    public record StartResponse(AskConversation conversation, List<MemoryEvent> savedFormEvents) {}

    public record StreamTurnRequest(String content, Long modelId, String responseDetail, Boolean replyToLast) {}

    public record CompareStreamRequest(List<Long> modelIds, String content, String responseDetail, Boolean replyToLast) {}

    public record MessageStatusResponse(AskMessage message, boolean extractionPending) {}

    // ------------------------------------------------------------------ Prefill & Conversation CRUD

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public Map<String, String> formPrefill(AuthUser u, long promptId) {
        PromptService.Prompt p = requireApprovedPrompt(u, promptId);
        List<PromptVariable> vars = p.currentVersion() == null ? List.of() : p.currentVersion().variables();
        Map<String, FinanceFact> byKey = new LinkedHashMap<>();
        for (FinanceFact f : profile.listActiveFacts(u.id())) {
            byKey.put(f.fieldKey(), f);
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (PromptVariable v : vars) {
            if (v.factKey() != null && !v.factKey().isBlank()) {
                FinanceFact f = byKey.get(v.factKey());
                if (f != null && f.value() != null) {
                    if ("NUMBER".equals(v.effectiveType()) && f.value().amount() != null) {
                        out.put(v.name(), f.value().amount().stripTrailingZeros().toPlainString());
                    } else {
                        String formatted = f.value().amount() != null
                                ? FinanceParser.formatInrNumber(f.value().amount())
                                : f.value().text();
                        if (formatted != null && !formatted.isBlank()) {
                            out.put(v.name(), formatted);
                        }
                    }
                    continue;
                }
            }
            // Auto-fill identity name fields with the signed-in user's own name
            String varLower = v.name().toLowerCase(Locale.ROOT);
            if (Set.of("customer_name", "employee_name", "user_name", "full_name", "name").contains(varLower)
                    && u.displayName() != null && !u.displayName().isBlank()) {
                out.put(v.name(), u.displayName().trim());
            }
        }
        return out;
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public List<AskConversation> listConversations(AuthUser u) {
        return jdbc.sql("""
                SELECT ac.id, ac.user_id, ac.prompt_id, p.name AS prompt_name, ac.model_id,
                       m.display_name AS model_display_name, ac.title, ac.created_at, ac.updated_at
                FROM ask_conversations ac
                LEFT JOIN prompts p ON p.id = ac.prompt_id
                LEFT JOIN models m ON m.id = ac.model_id
                WHERE ac.user_id = ? AND ac.workspace_id = ?
                ORDER BY ac.updated_at DESC, ac.id DESC""")
                .param(u.id()).param(u.workspaceId())
                .query((rs, i) -> new AskConversation(
                        rs.getLong("id"), rs.getLong("user_id"),
                        (Long) rs.getObject("prompt_id"), rs.getString("prompt_name"),
                        (Long) rs.getObject("model_id"), rs.getString("model_display_name"),
                        rs.getString("title"), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class), List.of()))
                .list();
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversation getConversation(AuthUser u, long conversationId) {
        AskConversation header = requireOwnedConversation(u, conversationId);
        List<AskMessage> messages = listMessages(conversationId);
        return new AskConversation(header.id(), header.userId(), header.promptId(), header.promptName(),
                header.modelId(), header.modelDisplayName(), header.title(), header.createdAt(),
                header.updatedAt(), messages);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void deleteConversation(AuthUser u, long conversationId) {
        requireOwnedConversation(u, conversationId);
        jdbc.sql("DELETE FROM ask_conversations WHERE id = ? AND user_id = ?").param(conversationId).param(u.id()).update();
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public StartResponse startConversation(AuthUser u, StartRequest req) {
        if (req == null || req.promptId() == null) {
            throw ApiException.badRequest("promptId is required");
        }
        PromptService.Prompt p = requireApprovedPrompt(u, req.promptId());
        PromptService.Version ver = p.currentVersion();
        ModelInfo model = req.modelId() != null
                ? models.requireUsable(req.modelId())
                : models.list(true).stream().findFirst().orElseThrow(() -> ApiException.badRequest("No usable models are enabled"));

        Map<String, String> values = req.values() == null ? Map.of() : req.values();
        List<PromptVariable> vars = ver == null ? List.of() : ver.variables();

        // Save FORM facts before template resolution so {{profile.<key>}} works in the very first turn too
        List<MemoryEvent> savedFormEvents = persistFormFacts(u, vars, values);

        PromptService.ResolvedPrompt resolved = prompts.resolve(
                u,
                ver == null ? "" : ver.systemInstructions(),
                ver == null ? "{{question}}" : ver.userTemplate(),
                vars,
                values);

        String title = req.title() != null && !req.title().isBlank()
                ? req.title().trim()
                : buildTitle(p.name(), values, resolved.user());

        long convId = jdbc.sql("""
                INSERT INTO ask_conversations (workspace_id, user_id, prompt_id, model_id, title)
                VALUES (?,?,?,?,?) RETURNING id""")
                .param(u.workspaceId()).param(u.id()).param(p.id()).param(model.id()).param(title)
                .query(Long.class).single();

        String detail = ResponseDetail.parse(req.responseDetail()).name();
        String firstUserMsg = resolved.user() == null ? "" : resolved.user().trim();
        if (!firstUserMsg.isBlank()) {
            jdbc.sql("""
                    INSERT INTO ask_messages (conversation_id, role, content, response_detail)
                    VALUES (?, 'USER', ?, ?)""")
                    .param(convId).param(firstUserMsg).param(detail).update();
        }
        return new StartResponse(getConversation(u, convId), savedFormEvents);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public MessageStatusResponse getMessageStatus(AuthUser u, long conversationId, long messageId) {
        requireOwnedConversation(u, conversationId);
        AskMessage msg = listMessages(conversationId).stream()
                .filter(m -> m.id() == messageId)
                .findFirst()
                .orElseThrow(() -> ApiException.notFound("Ask message"));
        return new MessageStatusResponse(msg, memory.isPending(messageId));
    }

    // ------------------------------------------------------------------ Streaming single turn

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void streamTurn(AuthUser u, long conversationId, StreamTurnRequest req, SseStreams.Session sse) {
        executor.submit(() -> executeStreamTurn(u, conversationId, req, sse));
    }

    private void executeStreamTurn(AuthUser u, long conversationId, StreamTurnRequest req, SseStreams.Session sse) {
        try {
            AskConversation conv = requireOwnedConversation(u, conversationId);
            ModelInfo model = req != null && req.modelId() != null
                    ? models.requireUsable(req.modelId())
                    : (conv.modelId() != null ? models.requireUsable(conv.modelId())
                    : models.list(true).stream().findFirst().orElseThrow(() -> ApiException.badRequest("No usable models are enabled")));
            ResponseDetail detail = ResponseDetail.parse(req == null ? null : req.responseDetail());

            UserTurn userTurn = resolveOrInsertUserTurn(conv, model, detail, req == null ? null : req.content(),
                    req != null && Boolean.TRUE.equals(req.replyToLast()));

            boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
            sse.send(Map.of(
                    "type", "init",
                    "conversationId", conversationId,
                    "userMessageId", userTurn.messageId(),
                    "modelId", model.id(),
                    "modelDisplayName", model.displayName(),
                    "demo", demo));

            TaskPromptSpec taskSpec = loadTaskSpec(u, conv.promptId());
            List<FinanceFact> activeFacts = profile.listActiveFacts(u.id());
            Map<String, FinanceField> fmap = profile.fieldMap();
            List<ComputedMetric> metrics = FinanceCalculator.computeAll(activeFacts, fmap);
            List<AskMessage> allMsgs = listMessages(conversationId);
            List<ChatMessage> history = buildPriorHistory(allMsgs, userTurn.messageId());
            List<String> allUserTexts = collectUserTexts(allMsgs);

            String clarifyingQuestion = userTurn.isFirstFormMessage() ? null
                    : memory.prepareClarificationQuestion(u.id(), conversationId, userTurn.content());

            GeneratedReply reply = callAndPersistAssistant(
                    u, conversationId, model, detail, taskSpec, activeFacts, metrics, history,
                    userTurn.content(), allUserTexts, clarifyingQuestion, demo, sse);

            boolean runMem = shouldTriggerAsyncMemory(u.id(), userTurn.content(), userTurn.isFirstFormMessage());
            if (runMem) {
                memory.markPending(reply.saved().id());
            }

            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("type", "done");
            donePayload.put("conversationId", conversationId);
            donePayload.put("message", reply.saved());
            donePayload.put("droppedHistoryCount", reply.droppedHistoryCount());
            donePayload.put("extractionPending", runMem);
            donePayload.put("spend", budgets.personalSpend(u));
            sse.send(donePayload);
            sse.complete();

            if (runMem) {
                memory.extractAsync(u.id(), u.workspaceId(), userTurn.messageId(), reply.saved().id(),
                        userTurn.content(), demo);
            }
        } catch (Exception e) {
            log.warn("Finance Ask stream error for conversation {}: {}", conversationId, e.getMessage());
            sse.send(Map.of("type", "error", "message", friendlyError(e)));
            sse.complete();
        }
    }

    // ------------------------------------------------------------------ Streaming side-by-side 2-3 models

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void streamCompareTurn(AuthUser u, long conversationId, CompareStreamRequest req, SseStreams.Session sse) {
        executor.submit(() -> executeCompareTurn(u, conversationId, req, sse));
    }

    private void executeCompareTurn(AuthUser u, long conversationId, CompareStreamRequest req, SseStreams.Session sse) {
        try {
            AskConversation conv = requireOwnedConversation(u, conversationId);
            List<Long> rawIds = req == null || req.modelIds() == null ? List.of() : req.modelIds().stream().distinct().toList();
            if (rawIds.isEmpty() || rawIds.size() > 3) {
                throw ApiException.badRequest("Select 1 to 3 models to compare");
            }
            List<ModelInfo> chosen = rawIds.stream().map(models::requireUsable).toList();
            ResponseDetail detail = ResponseDetail.parse(req.responseDetail());

            UserTurn userTurn = resolveOrInsertUserTurn(conv, chosen.get(0), detail, req.content(),
                    Boolean.TRUE.equals(req.replyToLast()));

            boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
            sse.send(Map.of(
                    "type", "compare_init",
                    "conversationId", conversationId,
                    "userMessageId", userTurn.messageId(),
                    "modelIds", rawIds,
                    "demo", demo));

            TaskPromptSpec taskSpec = loadTaskSpec(u, conv.promptId());
            List<FinanceFact> activeFacts = profile.listActiveFacts(u.id());
            Map<String, FinanceField> fmap = profile.fieldMap();
            List<ComputedMetric> metrics = FinanceCalculator.computeAll(activeFacts, fmap);
            List<AskMessage> allMsgs = listMessages(conversationId);
            List<ChatMessage> history = buildPriorHistory(allMsgs, userTurn.messageId());
            List<String> allUserTexts = collectUserTexts(allMsgs);

            String clarifyingQuestion = userTurn.isFirstFormMessage() ? null
                    : memory.prepareClarificationQuestion(u.id(), conversationId, userTurn.content());

            List<CompletableFuture<AskMessage>> futures = chosen.stream()
                    .map(m -> CompletableFuture.supplyAsync(() -> {
                        try {
                            GeneratedReply r = callAndPersistAssistant(
                                    u, conversationId, m, detail, taskSpec, activeFacts, metrics,
                                    history, userTurn.content(), allUserTexts, clarifyingQuestion, demo, sse);
                            sse.send(Map.of("type", "model_done", "modelId", m.id(), "message", r.saved()));
                            return r.saved();
                        } catch (Exception ex) {
                            sse.send(Map.of("type", "model_error", "modelId", m.id(), "message", friendlyError(ex)));
                            return null;
                        }
                    }, executor))
                    .toList();

            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            Long firstMsgId = futures.stream()
                    .map(CompletableFuture::join)
                    .filter(Objects::nonNull)
                    .map(AskMessage::id)
                    .findFirst().orElse(null);

            boolean runMem = firstMsgId != null && shouldTriggerAsyncMemory(u.id(), userTurn.content(), userTurn.isFirstFormMessage());
            if (runMem) {
                memory.markPending(firstMsgId);
            }

            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("type", "all_done");
            donePayload.put("conversationId", conversationId);
            donePayload.put("primaryMessageId", firstMsgId);
            donePayload.put("extractionPending", runMem);
            donePayload.put("spend", budgets.personalSpend(u));
            sse.send(donePayload);
            sse.complete();

            if (runMem) {
                memory.extractAsync(u.id(), u.workspaceId(), userTurn.messageId(), firstMsgId,
                        userTurn.content(), demo);
            }
        } catch (Exception e) {
            sse.send(Map.of("type", "error", "message", friendlyError(e)));
            sse.complete();
        }
    }

    // ------------------------------------------------------------------ Internal execution & persistence helpers

    private record GeneratedReply(AskMessage saved, int droppedHistoryCount) {}
    private record TaskPromptSpec(Long promptId, String systemInstructions, String outputFormat, JsonNode outputSchema) {}
    private record UserTurn(long messageId, String content, boolean isFirstFormMessage) {}

    private GeneratedReply callAndPersistAssistant(AuthUser u, long conversationId, ModelInfo model,
                                                 ResponseDetail detail, TaskPromptSpec taskSpec,
                                                 List<FinanceFact> activeFacts, List<ComputedMetric> metrics,
                                                 List<ChatMessage> history, String question, List<String> allUserTexts,
                                                 String clarifyingQuestion, boolean demo, SseStreams.Session sse) {
        int timeoutSec = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        int workspaceMax = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);
        String outFmt = taskSpec.outputFormat();
        boolean thinking = ResponseDetail.isThinkingModel(model, false);
        int maxOut = ResponseDetail.computeMaxOutputTokens(detail, outFmt, model.maxOutputTokens(),
                workspaceMax, thinking, ResponseDetail.REASONING_ALLOWANCE_TOKENS);

        FinanceContextAssembler.Assembled assembled = FinanceContextAssembler.assemble(
                taskSpec.systemInstructions(), u.displayName(), activeFacts, metrics, profile.listFields(),
                history, question, model, maxOut, clarifyingQuestion);
        String effectiveSystem = ResponseDetail.effectiveSystem(assembled.systemPrompt(), detail, outFmt);

        JsonNode activeSchema = "JSON".equalsIgnoreCase(outFmt) ? taskSpec.outputSchema() : null;
        int approxIn = TokenUsage.estimateRequestTokens(model, effectiveSystem, assembled.messages(), outFmt, activeSchema);
        String ctxErr = TokenUsage.contextWindowError(model, approxIn, maxOut);
        if (ctxErr != null) {
            throw ApiException.badRequest(ctxErr);
        }

        ProviderRequest req = new ProviderRequest(
                model.providerCode(), model.modelIdentifier(), effectiveSystem, assembled.messages(),
                outFmt, activeSchema, maxOut, model.supportsNativeJsonSchema(), model.supportsJsonMode(),
                1, model.supportsEffort() ? "low" : null);

        long start = System.nanoTime();
        ProviderResult res = gateway.callStreaming(req, demo, Duration.ofSeconds(timeoutSec), new ModelAdapter.StreamListener() {
            @Override public void onFirstToken(int ttftMs) {
                sse.send(Map.of("type", "first_token", "modelId", model.id(), "ttftMs", ttftMs));
            }
            @Override public void onDelta(String delta) {
                sse.send(Map.of("type", "delta", "modelId", model.id(), "delta", delta));
            }
        }, sse.cancellation());
        int latency = (int) ((System.nanoTime() - start) / 1_000_000);

        String answer = res.text() == null ? "" : res.text();
        JsonNode parsedJson = null;
        if ("JSON".equalsIgnoreCase(outFmt)) {
            JsonValidationService.Result v = json.validate(answer, activeSchema);
            if (v.parseStatus().name().equals("VALID") || v.schemaStatus().name().equals("VALID")) {
                try { parsedJson = Jsons.read(answer); } catch (Exception ignored) {}
            }
        }

        VerificationReport verification = FinanceNumberVerifier.verify(answer, activeFacts, metrics, allUserTexts);
        List<Citation> citations = extractCitations(answer, activeFacts, metrics);
        BigDecimal totalCost = computeCost(model.id(), res.usage());

        long assistantId = jdbc.sql("""
                INSERT INTO ask_messages (
                    conversation_id, role, model_id, content, response_detail,
                    citations, verification, memory_events, input_tokens, output_tokens,
                    cost, latency_ms, is_demo
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""")
                .param(conversationId).param("ASSISTANT").param(model.id()).param(answer).param(detail.name())
                .param(Jsons.jsonb(citations)).param(Jsons.jsonb(verification)).param(Jsons.jsonb(List.of()))
                .param(res.usage().inputTokens()).param(res.usage().outputTokens())
                .param(totalCost).param(latency).param(demo)
                .query(Long.class).single();

        if (parsedJson != null) {
            // store structured output note alongside verification? Keep parsedJson computed cleanly in response;
            // also check rawJson on reload if content is valid JSON
        }

        try {
            usage.recordAskMessage(u.id(), model.id(), taskSpec.promptId(), assistantId, res.usage());
        } catch (RuntimeException e) {
            log.warn("Ask message {} usage recording failed: {}", assistantId, e.toString());
        }

        AskMessage saved = getMessageById(conversationId, assistantId);
        return new GeneratedReply(saved, assembled.droppedHistoryCount());
    }

    private UserTurn resolveOrInsertUserTurn(AskConversation conv, ModelInfo model, ResponseDetail detail,
                                             String content, boolean replyToLast) {
        if (replyToLast && (content == null || content.isBlank())) {
            record Row(long id, String content) {}
            Row last = jdbc.sql("""
                    SELECT id, content FROM ask_messages
                    WHERE conversation_id = ? AND role = 'USER'
                    ORDER BY id DESC LIMIT 1""")
                    .param(conv.id())
                    .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2)))
                    .optional()
                    .orElseThrow(() -> ApiException.badRequest("No user message to answer"));
            long totalMsgs = jdbc.sql("SELECT COUNT(*) FROM ask_messages WHERE conversation_id = ?").param(conv.id()).query(Long.class).single();
            return new UserTurn(last.id(), last.content(), totalMsgs == 1);
        }
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.isEmpty()) {
            throw ApiException.badRequest("Message content is required");
        }
        long userMsgId = jdbc.sql("""
                INSERT INTO ask_messages (conversation_id, role, content, response_detail)
                VALUES (?, 'USER', ?, ?) RETURNING id""")
                .param(conv.id()).param(trimmed).param(detail.name()).query(Long.class).single();
        jdbc.sql("UPDATE ask_conversations SET model_id = ?, updated_at = now() WHERE id = ?")
                .param(model.id()).param(conv.id()).update();
        return new UserTurn(userMsgId, trimmed, false);
    }

    private boolean shouldTriggerAsyncMemory(long userId, String userText, boolean isFirstFormMessage) {
        if (userText == null || userText.isBlank()) return false;
        if (!profile.getConsent(userId).rememberFacts()) return false;
        // On opening form submission, factKey fields were already saved explicitly as FORM facts, unless free text added extra details/secrets
        if (isFirstFormMessage && !FinanceSafetyFilter.containsSecret(userText)) {
            return false;
        }
        return FinanceSafetyFilter.containsSecret(userText) || FinanceExtractor.shouldRunExtractor(userText, profile.listFields());
    }

    private List<MemoryEvent> persistFormFacts(AuthUser u, List<PromptVariable> vars, Map<String, String> values) {
        if (!profile.getConsent(u.id()).rememberFacts()) return List.of();
        Map<String, FinanceField> fmap = profile.fieldMap();
        List<MemoryEvent> events = new ArrayList<>();
        for (PromptVariable v : vars) {
            if (v.factKey() == null || v.factKey().isBlank()) continue;
            String raw = values.get(v.name());
            if (raw == null || raw.isBlank()) continue;
            if (FinanceSafetyFilter.containsSecret(raw)) {
                events.add(new MemoryEvent("SAFETY_SKIP", null, null, v.factKey(), v.effectiveLabel(),
                        "For your safety I didn't save that", 1.0, null, null));
                continue;
            }
            FinanceField def = fmap.get(v.factKey());
            String defPeriod = def != null ? def.defaultPeriod() : "NONE";
            FactValue parsed = FinanceParser.parse(raw, defPeriod);
            try {
                var out = profile.upsertFact(u.id(), u.workspaceId(), v.factKey(), parsed, "FORM", null, raw, 1.0);
                if (out.outcome() != FinanceExtractor.ReconcileOutcome.SKIP) {
                    events.add(new MemoryEvent("SAVED", out.fact().id(), out.previousFactId(), out.fact().fieldKey(),
                            out.fact().label(), "Saved: " + out.fact().label() + " " + FinanceParser.formatValue(out.fact().value()),
                            1.0, raw, parsed.period()));
                }
            } catch (RuntimeException e) {
                log.debug("Skipping form fact {}: {}", v.factKey(), e.getMessage());
            }
        }
        return events;
    }

    private TaskPromptSpec loadTaskSpec(AuthUser u, Long promptId) {
        if (promptId == null) {
            return new TaskPromptSpec(null,
                    "You are a helpful personal finance assistant. Answer concisely and accurately from the user's profile facts.",
                    "TEXT", null);
        }
        PromptService.Prompt p = requireApprovedPrompt(u, promptId);
        PromptService.Version v = p.currentVersion();
        if (v == null) {
            return new TaskPromptSpec(promptId, "", "TEXT", null);
        }
        return new TaskPromptSpec(promptId, v.systemInstructions(), v.outputFormat(), v.outputSchema());
    }

    private PromptService.Prompt requireApprovedPrompt(AuthUser u, long promptId) {
        PromptService.Prompt p = prompts.get(u, promptId);
        if (p.status() != PromptService.Status.APPROVED) {
            throw ApiException.badRequest("Only APPROVED prompts can be run in Ask");
        }
        return p;
    }

    private AskConversation requireOwnedConversation(AuthUser u, long conversationId) {
        return jdbc.sql("""
                SELECT ac.id, ac.user_id, ac.prompt_id, p.name AS prompt_name, ac.model_id,
                       m.display_name AS model_display_name, ac.title, ac.created_at, ac.updated_at
                FROM ask_conversations ac
                LEFT JOIN prompts p ON p.id = ac.prompt_id
                LEFT JOIN models m ON m.id = ac.model_id
                WHERE ac.id = ? AND ac.user_id = ? AND ac.workspace_id = ?""")
                .param(conversationId).param(u.id()).param(u.workspaceId())
                .query((rs, i) -> new AskConversation(
                        rs.getLong("id"), rs.getLong("user_id"),
                        (Long) rs.getObject("prompt_id"), rs.getString("prompt_name"),
                        (Long) rs.getObject("model_id"), rs.getString("model_display_name"),
                        rs.getString("title"), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class), List.of()))
                .optional()
                // Strict privacy: callers (including admins) receive 404 on someone else's Ask chat
                .orElseThrow(() -> ApiException.notFound("Ask conversation"));
    }

    private List<AskMessage> listMessages(long conversationId) {
        return jdbc.sql("""
                SELECT am.id, am.conversation_id, am.role, am.model_id, m.display_name AS model_display_name,
                       m.provider_code, m.model_identifier, am.content, am.response_detail,
                       am.citations::text AS citations_json, am.verification::text AS verification_json,
                       am.memory_events::text AS memory_events_json,
                       am.input_tokens, am.output_tokens, am.cost, am.latency_ms, am.is_demo, am.created_at
                FROM ask_messages am
                LEFT JOIN models m ON m.id = am.model_id
                WHERE am.conversation_id = ?
                ORDER BY am.id ASC""")
                .param(conversationId)
                .query((rs, i) -> mapMessage(rs))
                .list();
    }

    private AskMessage getMessageById(long conversationId, long messageId) {
        return listMessages(conversationId).stream()
                .filter(m -> m.id() == messageId)
                .findFirst().orElseThrow();
    }

    private AskMessage mapMessage(java.sql.ResultSet rs) throws java.sql.SQLException {
        String content = rs.getString("content");
        List<Citation> citations = parseCitations(rs.getString("citations_json"));
        VerificationReport verification = parseVerification(rs.getString("verification_json"));
        List<MemoryEvent> memEvents = FinanceProfileService.parseMemoryEvents(rs.getString("memory_events_json"));
        JsonNode rawJson = null;
        if ("ASSISTANT".equals(rs.getString("role")) && content != null && content.trim().startsWith("{")) {
            try { rawJson = Jsons.read(content.trim()); } catch (Exception ignored) {}
        }
        return new AskMessage(
                rs.getLong("id"),
                rs.getLong("conversation_id"),
                rs.getString("role"),
                (Long) rs.getObject("model_id"),
                rs.getString("model_display_name"),
                rs.getString("provider_code"),
                rs.getString("model_identifier"),
                content,
                rs.getString("response_detail"),
                citations,
                verification,
                memEvents,
                (Integer) rs.getObject("input_tokens"),
                (Integer) rs.getObject("output_tokens"),
                rs.getBigDecimal("cost"),
                (Integer) rs.getObject("latency_ms"),
                rs.getBoolean("is_demo"),
                rawJson,
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static List<Citation> extractCitations(String answer, List<FinanceFact> facts, List<ComputedMetric> metrics) {
        if (answer == null || answer.isBlank()) return List.of();
        Map<Long, FinanceFact> factMap = new LinkedHashMap<>();
        for (FinanceFact f : facts) factMap.put(f.id(), f);
        Map<String, ComputedMetric> metricMap = new LinkedHashMap<>();
        for (ComputedMetric m : metrics) metricMap.put(m.id(), m);

        Map<String, Citation> out = new LinkedHashMap<>();
        Matcher m = CITATION_TAG.matcher(answer);
        while (m.find()) {
            String kind = m.group(1);
            String num = m.group(2);
            String refId = kind + num;
            if (out.containsKey(refId)) continue;
            if ("F".equals(kind)) {
                try {
                    long fid = Long.parseLong(num);
                    FinanceFact f = factMap.get(fid);
                    if (f != null) {
                        String date = f.createdAt() == null ? "" : ", " + SHORT_DATE.format(f.createdAt());
                        out.put(refId, new Citation(refId, "FACT", f.label(),
                                "from " + f.source().toLowerCase(Locale.ROOT) + date, f.id(), f.fieldKey()));
                    }
                } catch (NumberFormatException ignored) {}
            } else if ("C".equals(kind)) {
                ComputedMetric cm = metricMap.get(refId);
                if (cm != null) {
                    out.put(refId, new Citation(refId, "CALCULATED", cm.label(),
                            "calculated", null, null));
                }
            }
        }
        return List.copyOf(out.values());
    }

    private BigDecimal computeCost(long modelId, TokenUsage u) {
        if (u == null) return BigDecimal.ZERO;
        Optional<Pricing> p = models.activePricing(modelId);
        if (p.isEmpty()) return BigDecimal.ZERO;
        return CostCalculator.calculate(p.get(), u).totalCost();
    }

    private static List<ChatMessage> buildPriorHistory(List<AskMessage> allMsgs, long currentUserMsgId) {
        List<ChatMessage> history = new ArrayList<>();
        for (AskMessage m : allMsgs) {
            if (m.id() >= currentUserMsgId) break;
            if ("USER".equals(m.role())) {
                history.add(ChatMessage.user(m.content()));
            } else if ("ASSISTANT".equals(m.role())) {
                // If multiple side-by-side compare replies exist between user turns, keep at most the first per turn
                if (!history.isEmpty() && "assistant".equals(history.get(history.size() - 1).role())) continue;
                history.add(ChatMessage.assistant(m.content()));
            }
        }
        return history;
    }

    private static List<String> collectUserTexts(List<AskMessage> allMsgs) {
        return allMsgs.stream().filter(m -> "USER".equals(m.role())).map(AskMessage::content).toList();
    }

    private static List<Citation> parseCitations(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try { return Jsons.MAPPER.readValue(raw, CITATIONS_TYPE); } catch (Exception e) { return List.of(); }
    }

    private static VerificationReport parseVerification(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Jsons.MAPPER.readValue(raw, VerificationReport.class); } catch (Exception e) { return null; }
    }

    private static String buildTitle(String promptName, Map<String, String> values, String resolvedUser) {
        String q = values.get("question");
        String candidate = (q != null && !q.isBlank()) ? q : (promptName != null ? promptName : resolvedUser);
        if (candidate == null || candidate.isBlank()) return "Finance chat";
        String oneLine = candidate.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 100 ? oneLine : oneLine.substring(0, 97) + "...";
    }

    private static String friendlyError(Exception e) {
        if (e instanceof ApiException ae) return ae.getMessage();
        return e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : "Unable to generate response right now.";
    }
}
