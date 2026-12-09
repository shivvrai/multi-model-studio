package com.promptlab.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.budgets.BudgetService;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.common.SseStreams;
import com.promptlab.experiments.CostEstimateService;
import com.promptlab.experiments.ResponseDetail;
import com.promptlab.finance.*;
import com.promptlab.finance.FinanceModels.Citation;
import com.promptlab.finance.FinanceModels.ComputedMetric;
import com.promptlab.finance.FinanceModels.FinanceFact;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.finance.FinanceModels.VerificationReport;
import com.promptlab.json.JsonValidationService;
import com.promptlab.memory.MemoryExtractionService.Clarification;
import com.promptlab.memory.MemoryModels.*;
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
import org.springframework.scheduling.annotation.Scheduled;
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
 * Multi-model Consumer Ask service (OpenRouter-style 1..4 parallel models per turn, per-model independent history,
 * per-assistant scoped memory injection, Text/JSON toggle, pre-send cost estimation, retry, rating, temporary chats,
 * and post-answer BigDecimal verification for Finance assistants).
 */
@Service
public class AskChatService {
    private static final Logger log = LoggerFactory.getLogger(AskChatService.class);
    private static final Pattern CITATION_TAG = Pattern.compile("\\[(M|F|C)(\\d+)]");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("d MMM");
    private static final TypeReference<List<Citation>> CITATIONS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<String>> ERRORS_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final PromptService prompts;
    private final ModelRegistryService models;
    private final SettingsService settings;
    private final ProviderGateway gateway;
    private final MemoryService memoryService;
    private final MemoryExtractionService extractionService;
    private final JsonValidationService json;
    private final UsageService usage;
    private final BudgetService budgets;
    private final ExactTokenCounter tokenCounter;
    private final ExecutorService executor;

    public AskChatService(JdbcClient jdbc, PromptService prompts, ModelRegistryService models,
                          SettingsService settings, ProviderGateway gateway, MemoryService memoryService,
                          MemoryExtractionService extractionService, JsonValidationService json,
                          UsageService usage, BudgetService budgets, ExactTokenCounter tokenCounter,
                          ExecutorService modelCallExecutor) {
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.models = models;
        this.settings = settings;
        this.gateway = gateway;
        this.memoryService = memoryService;
        this.extractionService = extractionService;
        this.json = json;
        this.usage = usage;
        this.budgets = budgets;
        this.tokenCounter = tokenCounter;
        this.executor = modelCallExecutor;
    }

    // ------------------------------------------------------------------ Requests & Responses

    public record StartRequest(Long promptId, Long modelId, List<Long> modelIds, Map<String, String> values,
                               String responseDetail, String outputFormat, Boolean temporary, String title) {}

    public record StartResponse(AskConversationSummary conversation, List<MemoryEvent> savedFormEvents) {}

    public record StreamTurnRequest(String content, Long modelId, List<Long> modelIds, String responseDetail,
                                    String outputFormat, Boolean replyToLast) {}

    public record CompareStreamRequest(List<Long> modelIds, String content, String responseDetail,
                                       String outputFormat, Boolean replyToLast) {}

    public record EstimateRequest(Long conversationId, Long promptId, List<Long> modelIds,
                                  Map<String, String> values, String content, String responseDetail,
                                  String outputFormat, Boolean temporary) {}

    public record MessageStatusResponse(AskMessageDto message, boolean extractionPending) {}

    private record TaskSpec(Long promptId, String name, String category, String systemInstructions,
                            String outputFormat, JsonNode outputSchema, List<String> memoryTypes,
                            boolean memoryWrite) {}

    private record UserTurn(long id, String content, boolean isFirstFormMessage) {}

    // ------------------------------------------------------------------ Assistants, Prefill & Conversations

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public List<PromptService.ConsumerPrompt> listAssistants(AuthUser u, String q, String category) {
        return prompts.listApprovedForAsk(u, q, category).stream()
                .filter(p -> p.variables().stream().anyMatch(v -> "question".equalsIgnoreCase(v.name())))
                .sorted(Comparator.comparingInt((PromptService.ConsumerPrompt p) -> {
                    String n = p.name() == null ? "" : p.name().toLowerCase(Locale.ROOT);
                    if (n.contains("general assistant")) return 0;
                    if (n.contains("science")) return 1;
                    if (n.contains("life")) return 2;
                    if (n.contains("finance")) return 3;
                    return 4;
                }).thenComparing(PromptService.ConsumerPrompt::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public Map<String, String> formPrefill(AuthUser u, long promptId) {
        PromptService.Prompt p = requireApprovedPrompt(u, promptId);
        List<PromptVariable> vars = p.currentVersion() == null ? List.of() : p.currentVersion().variables();
        List<MemoryItem> clear = memoryService.listActiveMemories(u.id(), p.memoryTypes(), false, false);
        Map<String, MemoryItem> byKey = new LinkedHashMap<>();
        for (MemoryItem m : clear) byKey.putIfAbsent(m.key(), m);

        Map<String, String> out = new LinkedHashMap<>();
        for (PromptVariable v : vars) {
            if (v.factKey() == null || v.factKey().isBlank()) continue;
            MemoryItem item = byKey.get(v.factKey());
            if (item == null) continue;
            if ("FINANCE".equalsIgnoreCase(item.type()) && item.value() != null && item.value().amount() != null) {
                out.put(v.name(), FinanceParser.formatValue(item.value().toFactValue()));
            } else if (item.value() != null && item.value().text() != null && !item.value().text().isBlank()) {
                out.put(v.name(), item.value().text());
            } else if (item.text() != null && !item.text().isBlank()) {
                out.put(v.name(), item.text());
            }
        }
        return out;
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public List<AskConversationSummary> listConversations(AuthUser u) {
        List<Long> ids = jdbc.sql("""
                SELECT id FROM ask_conversations
                WHERE user_id = ? AND workspace_id = ?
                ORDER BY pinned DESC, updated_at DESC, id DESC LIMIT 60""")
                .param(u.id()).param(u.workspaceId()).query(Long.class).list();
        return ids.stream().map(id -> requireOwnedConversation(u, id)).toList();
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversationSummary getConversation(AuthUser u, long conversationId) {
        AskConversationSummary c = requireOwnedConversation(u, conversationId);
        List<AskMessageDto> msgs = listMessages(conversationId);
        return new AskConversationSummary(c.id(), c.userId(), c.promptId(), c.promptName(), c.promptCategory(),
                c.promptIcon(), c.modelId(), c.modelDisplayName(), c.title(), c.temporary(), c.pinned(),
                c.totalInputTokens(), c.totalOutputTokens(), c.totalCost(),
                c.createdAt(), c.updatedAt(), msgs);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversationSummary updateConversation(AuthUser u, long conversationId, String title, Boolean pinned) {
        requireOwnedConversation(u, conversationId);
        if (title != null) {
            String t = title.trim();
            if (t.isEmpty()) throw ApiException.badRequest("Title must not be blank");
            if (t.length() > 200) t = t.substring(0, 200);
            jdbc.sql("UPDATE ask_conversations SET title = ?, updated_at = now() WHERE id = ? AND user_id = ?")
                    .param(t).param(conversationId).param(u.id()).update();
        }
        if (pinned != null) {
            jdbc.sql("UPDATE ask_conversations SET pinned = ? WHERE id = ? AND user_id = ?")
                    .param(pinned).param(conversationId).param(u.id()).update();
        }
        return getConversation(u, conversationId);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void deleteConversation(AuthUser u, long conversationId) {
        requireOwnedConversation(u, conversationId);
        jdbc.sql("DELETE FROM ask_conversations WHERE id = ? AND user_id = ?").param(conversationId).param(u.id()).update();
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversationSummary setPrimaryModel(AuthUser u, long conversationId, long modelId) {
        requireOwnedConversation(u, conversationId);
        models.requireUsable(modelId);
        jdbc.sql("UPDATE ask_conversations SET model_id = ?, updated_at = now() WHERE id = ? AND user_id = ?")
                .param(modelId).param(conversationId).param(u.id()).update();
        return getConversation(u, conversationId);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversationSummary setAssistant(AuthUser u, long conversationId, long promptId) {
        requireOwnedConversation(u, conversationId);
        requireApprovedPrompt(u, promptId);
        jdbc.sql("UPDATE ask_conversations SET prompt_id = ?, updated_at = now() WHERE id = ? AND user_id = ?")
                .param(promptId).param(conversationId).param(u.id()).update();
        return getConversation(u, conversationId);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public StartResponse startConversation(AuthUser u, StartRequest req) {
        if (req == null || req.promptId() == null) {
            throw ApiException.badRequest("promptId is required");
        }
        PromptService.Prompt p = requireApprovedPrompt(u, req.promptId());
        PromptService.Version ver = p.currentVersion();
        List<ModelInfo> chosen = resolveModels(req.modelIds(), req.modelId(), null);
        ModelInfo primaryModel = chosen.get(0);
        boolean temp = Boolean.TRUE.equals(req.temporary());

        Map<String, String> values = req.values() == null ? Map.of() : req.values();
        List<PromptVariable> vars = ver == null ? List.of() : ver.variables();

        // Save FORM memories ONLY when not temporary and assistant/user allow memory
        List<MemoryEvent> savedFormEvents = (!temp && p.memoryWrite())
                ? persistFormMemories(u, p.name(), vars, values)
                : List.of();

        // For temporary chats, use only explicit form inputs (never stored user_memories)
        Map<String, String> explicitMap = new LinkedHashMap<>();
        if (temp) {
            for (PromptVariable v : vars) {
                if (v.factKey() != null && !v.factKey().isBlank() && values.containsKey(v.name())) {
                    explicitMap.put(v.factKey(), values.get(v.name()));
                }
            }
        }
        // In Consumer Ask, never inject Playground dummy defaultValues into blank optional fields
        List<PromptVariable> resolveVars = vars.stream()
                .map(v -> !v.required() && (values.get(v.name()) == null || values.get(v.name()).isBlank())
                        ? new PromptVariable(v.name(), v.description(), v.required(), null, v.label(), v.type(), v.options(), v.factKey())
                        : v)
                .toList();
        PromptService.ResolvedPrompt resolved = temp
                ? prompts.resolve(ver == null ? "" : ver.systemInstructions(),
                        ver == null ? "{{question}}" : ver.userTemplate(), resolveVars, values, explicitMap)
                : prompts.resolve(u, ver == null ? "" : ver.systemInstructions(),
                        ver == null ? "{{question}}" : ver.userTemplate(), resolveVars, values);

        String title = req.title() != null && !req.title().isBlank()
                ? req.title().trim()
                : buildTitle(p.name(), values, resolved.user());

        long convId = jdbc.sql("""
                INSERT INTO ask_conversations (workspace_id, user_id, prompt_id, model_id, title, temporary)
                VALUES (?,?,?,?,?,?) RETURNING id""")
                .param(u.workspaceId()).param(u.id()).param(p.id()).param(primaryModel.id()).param(title).param(temp)
                .query(Long.class).single();

        String detail = ResponseDetail.parse(req.responseDetail()).name();
        String outFmt = normalizeOutputFormat(req.outputFormat(), "TEXT");
        String firstUserMsg = resolved.user() == null ? "" : resolved.user().trim();
        if (!firstUserMsg.isBlank()) {
            jdbc.sql("""
                    INSERT INTO ask_messages (conversation_id, role, content, response_detail, output_format)
                    VALUES (?, 'USER', ?, ?, ?)""")
                    .param(convId).param(firstUserMsg).param(detail).param(outFmt).update();
        }
        return new StartResponse(getConversation(u, convId), savedFormEvents);
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public MessageStatusResponse getMessageStatus(AuthUser u, long conversationId, long messageId) {
        requireOwnedConversation(u, conversationId);
        AskMessageDto msg = listMessages(conversationId).stream()
                .filter(m -> m.id() == messageId)
                .findFirst()
                .orElseThrow(() -> ApiException.notFound("Ask message"));
        return new MessageStatusResponse(msg, extractionService.isPending(messageId));
    }

    /** Daily/hourly scheduled purge: temporary chats live at most 24 hours. */
    @Scheduled(cron = "0 0 * * * *")
    public int purgeExpiredTemporaryChats() {
        int removed = jdbc.sql("""
                DELETE FROM ask_conversations
                WHERE temporary = TRUE AND created_at < now() - interval '24 hours'""")
                .update();
        if (removed > 0) {
            log.info("Purged {} expired temporary Ask conversations (>24h)", removed);
        }
        return removed;
    }

    // ------------------------------------------------------------------ Pre-send Token & Cost Estimator

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public CostEstimateService.Estimate estimateTurn(AuthUser u, EstimateRequest req) {
        if (req == null) throw ApiException.badRequest("Estimate request is required");
        ResponseDetail detail = ResponseDetail.parse(req.responseDetail());
        boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
        int maxSetting = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);

        TaskSpec taskSpec;
        boolean temp = Boolean.TRUE.equals(req.temporary());
        List<AskMessageDto> historyMsgs = List.of();
        Long defaultModelId = null;

        if (req.conversationId() != null) {
            AskConversationSummary conv = requireOwnedConversation(u, req.conversationId());
            temp = conv.temporary();
            defaultModelId = conv.modelId();
            taskSpec = loadTaskSpec(u, conv.promptId());
            historyMsgs = listMessages(conv.id());
        } else {
            taskSpec = loadTaskSpec(u, req.promptId());
        }

        List<ModelInfo> selected = resolveModels(req.modelIds(), null, defaultModelId);
        String outFmt = normalizeOutputFormat(req.outputFormat(), taskSpec.outputFormat());
        JsonNode activeSchema = resolveSchema(outFmt, taskSpec.outputSchema(), false);
        String question = req.content() == null ? "" : req.content().trim();
        if (question.isEmpty() && req.values() != null) {
            question = Optional.ofNullable(req.values().get("question")).orElse("");
        }

        boolean includeMemories = !temp && memoryService.isMemoryEnabled(u.id());
        List<MemoryItem> allowedMemories = includeMemories
                ? memoryService.listActiveMemories(u.id(), taskSpec.memoryTypes(), false, true)
                : List.of();
        boolean isFinance = "finance".equalsIgnoreCase(taskSpec.category());
        List<FinanceField> finFields = isFinance ? memoryService.listFinanceFields() : List.of();
        Map<String, FinanceField> finMap = isFinance ? memoryService.financeFieldMap() : Map.of();
        List<FinanceFact> finFacts = (isFinance && includeMemories) ? memoryService.listActiveFinanceFacts(u.id(), false) : List.of();
        List<ComputedMetric> metrics = (isFinance && includeMemories) ? FinanceCalculator.computeAll(finFacts, finMap) : List.of();

        List<CostEstimateService.ModelEstimate> rows = new ArrayList<>();
        Map<Long, BigDecimal> costByModel = new LinkedHashMap<>();
        BigDecimal expectedTotal = BigDecimal.ZERO;
        BigDecimal maxTotal = BigDecimal.ZERO;
        boolean allPriced = true;
        boolean anyExact = false, anyEstimated = false;

        for (ModelInfo m : selected) {
            boolean thinking = ResponseDetail.isThinkingModel(m, false);
            int maxOut = ResponseDetail.computeMaxOutputTokens(detail, outFmt, m.maxOutputTokens(),
                    maxSetting, thinking, ResponseDetail.REASONING_ALLOWANCE_TOKENS);
            List<ChatMessage> prior = historyMsgs.isEmpty() ? List.of()
                    : MemoryContextAssembler.buildModelPriorHistory(historyMsgs, m.id(), Long.MAX_VALUE);
            MemoryContextAssembler.Assembled asm = MemoryContextAssembler.assemble(
                    taskSpec.systemInstructions(), taskSpec.category(), allowedMemories, includeMemories,
                    metrics, finFields, prior, question, m, maxOut, outFmt, null);
            String effSys = ResponseDetail.effectiveSystem(asm.systemPrompt(), detail, outFmt);
            ExactTokenCounter.Result inRes = tokenCounter.countInputTokens(m, effSys, asm.messages(), outFmt, activeSchema, demo);
            int in = inRes.tokens();
            if (ExactTokenCounter.BASIS_EXACT.equals(inRes.basis())) anyExact = true;
            else anyEstimated = true;

            int expectedOut = Math.min(maxOut, detail.defaultOutputTokens());
            BigDecimal expected = null, max = null;
            if (m.activePricing() != null) {
                expected = CostCalculator.calculate(m.activePricing(), new TokenUsage(in, expectedOut, 0, 0, UsageSource.ESTIMATED)).totalCost();
                max = CostCalculator.calculate(m.activePricing(), new TokenUsage(in, maxOut, 0, 0, UsageSource.ESTIMATED)).totalCost();
                expectedTotal = expectedTotal.add(expected);
                maxTotal = maxTotal.add(max);
            } else {
                allPriced = false;
            }
            costByModel.put(m.id(), expected);
            rows.add(new CostEstimateService.ModelEstimate(
                    m.id(), m.displayName(), m.providerCode(), in, inRes.basis(), expectedOut,
                    "DEFAULT", maxOut, m.activePricing() != null, expected, max,
                    TokenUsage.contextWindowError(m, in, maxOut)));
        }

        int summaryIn = rows.isEmpty() ? 0 : rows.get(0).inputTokens();
        String overallBasis = anyExact && anyEstimated ? "mixed"
                : (anyExact ? ExactTokenCounter.BASIS_EXACT : ExactTokenCounter.BASIS_ESTIMATE);
        String note = demo
                ? "Demo mode: simulated output, nothing billed. Estimates show live API cost."
                : ("LOW".equals(detail.name()) && !"JSON".equalsIgnoreCase(outFmt) ? "Brief mode capped at 600 output tokens." : "");
        return new CostEstimateService.Estimate(
                demo, summaryIn, overallBasis, detail.name(), rows, expectedTotal, maxTotal,
                allPriced, budgets.warningsFor(u, costByModel), note);
    }

    // ------------------------------------------------------------------ Multi-model Parallel SSE + Retry

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void streamTurn(AuthUser u, long conversationId, StreamTurnRequest req, SseStreams.Session sse) {
        executor.submit(() -> executeStreamTurn(u, conversationId, req, sse));
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void streamCompareTurn(AuthUser u, long conversationId, CompareStreamRequest req, SseStreams.Session sse) {
        StreamTurnRequest mapped = new StreamTurnRequest(
                req == null ? null : req.content(),
                null,
                req == null ? null : req.modelIds(),
                req == null ? null : req.responseDetail(),
                req == null ? null : req.outputFormat(),
                req != null && Boolean.TRUE.equals(req.replyToLast()));
        executor.submit(() -> executeStreamTurn(u, conversationId, mapped, sse));
    }

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public void retryMessage(AuthUser u, long conversationId, long messageId,
                             String responseDetail, String outputFormat, SseStreams.Session sse) {
        executor.submit(() -> executeRetryMessage(u, conversationId, messageId, responseDetail, outputFormat, sse));
    }

    private void executeStreamTurn(AuthUser u, long conversationId, StreamTurnRequest req, SseStreams.Session sse) {
        try {
            AskConversationSummary conv = requireOwnedConversation(u, conversationId);
            List<ModelInfo> chosenModels = resolveModels(
                    req == null ? null : req.modelIds(),
                    req == null ? null : req.modelId(),
                    conv.modelId());
            ModelInfo primaryModel = chosenModels.get(0);
            ResponseDetail detail = ResponseDetail.parse(req == null ? null : req.responseDetail());
            TaskSpec taskSpec = loadTaskSpec(u, conv.promptId());
            String outFmt = normalizeOutputFormat(req == null ? null : req.outputFormat(), taskSpec.outputFormat());

            UserTurn userTurn = resolveOrInsertUserTurn(conv, primaryModel, detail, outFmt,
                    req == null ? null : req.content(),
                    req != null && Boolean.TRUE.equals(req.replyToLast()));

            Optional<Clarification> clarOpt = (!conv.temporary() && taskSpec.memoryWrite())
                    ? extractionService.prepareClarificationQuestion(u.id(), conv.id(), taskSpec.category(), userTurn.content())
                    : Optional.empty();
            String clarifyKey = clarOpt.map(Clarification::key).orElse(null);
            String clarifyQuestion = clarOpt.map(Clarification::question).orElse(null);

            List<AskMessageDto> allMsgs = listMessages(conv.id());
            boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
            int timeoutSec = Math.max(10, settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60));
            int maxOutSetting = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);

            boolean includeMemories = !conv.temporary() && memoryService.isMemoryEnabled(u.id());
            List<MemoryItem> allowedMemories = includeMemories
                    ? memoryService.listActiveMemories(u.id(), taskSpec.memoryTypes(), false, true)
                    : List.of();
            boolean isFinance = "finance".equalsIgnoreCase(taskSpec.category());
            List<FinanceField> finFields = isFinance ? memoryService.listFinanceFields() : List.of();
            Map<String, FinanceField> finMap = isFinance ? memoryService.financeFieldMap() : Map.of();
            List<FinanceFact> finFacts = (isFinance && includeMemories) ? memoryService.listActiveFinanceFacts(u.id(), false) : List.of();
            List<ComputedMetric> metrics = (isFinance && includeMemories) ? FinanceCalculator.computeAll(finFacts, finMap) : List.of();
            List<String> userTexts = collectUserTexts(allMsgs);
            JsonNode activeSchema = resolveSchema(outFmt, taskSpec.outputSchema(), clarifyQuestion != null);

            sse.send(Map.of(
                    "type", "start",
                    "conversationId", conv.id(),
                    "userMessageId", userTurn.id(),
                    "outputFormat", outFmt,
                    "clarifyKey", clarifyKey == null ? "" : clarifyKey,
                    "modelIds", chosenModels.stream().map(ModelInfo::id).toList()
            ));

            boolean singleModel = chosenModels.size() == 1;
            List<CompletableFuture<AskMessageDto>> futures = chosenModels.stream()
                    .map(model -> CompletableFuture.supplyAsync(() -> runSingleModelCall(
                            u, conv.id(), userTurn.id(), model, taskSpec, detail, outFmt, activeSchema,
                            allowedMemories, includeMemories, metrics, finFields, finFacts, allMsgs, userTexts,
                            userTurn.content(), clarifyKey, clarifyQuestion, demo, timeoutSec, maxOutSetting,
                            1, null, sse, singleModel), executor))
                    .toList();

            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            List<AskMessageDto> replies = new ArrayList<>();
            for (var f : futures) {
                replies.add(f.join());
            }

            List<Long> replyIds = replies.stream().map(AskMessageDto::id).toList();
            boolean triggered = shouldTriggerAsyncMemory(u.id(), conv.temporary(), taskSpec.memoryWrite(),
                    userTurn.content(), userTurn.isFirstFormMessage());
            if (triggered) {
                extractionService.markPending(userTurn.id());
                replyIds.forEach(extractionService::markPending);
                extractionService.extractAsync(u.id(), u.workspaceId(), conv.id(), userTurn.id(),
                        replyIds, taskSpec.name(), conv.temporary(), taskSpec.memoryWrite(),
                        userTurn.content(), demo);
            }

            jdbc.sql("UPDATE ask_conversations SET updated_at = now() WHERE id = ?").param(conv.id()).update();

            AskMessageDto primaryReply = replies.isEmpty() ? null : replies.get(0);
            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("type", "done");
            donePayload.put("conversationId", conv.id());
            donePayload.put("userMessageId", userTurn.id());
            donePayload.put("message", primaryReply);
            donePayload.put("messages", replies);
            donePayload.put("extractionPending", triggered);
            sse.send(donePayload);
            sse.complete();
        } catch (Exception e) {
            log.warn("Ask stream turn failed for conv {}: {}", conversationId, e.toString());
            sse.send(Map.of("type", "error", "error", friendlyError(e)));
            sse.complete();
        }
    }

    private void executeRetryMessage(AuthUser u, long conversationId, long failedMessageId,
                                     String detailRaw, String outFmtRaw, SseStreams.Session sse) {
        try {
            AskConversationSummary conv = requireOwnedConversation(u, conversationId);
            List<AskMessageDto> allMsgs = listMessages(conv.id());
            AskMessageDto target = allMsgs.stream()
                    .filter(m -> m.id() == failedMessageId && "ASSISTANT".equals(m.role()))
                    .findFirst()
                    .orElseThrow(() -> ApiException.notFound("Assistant message"));
            AskMessageDto userTurn = allMsgs.stream()
                    .filter(m -> "USER".equals(m.role()) && m.id() < target.id())
                    .reduce((a, b) -> b)
                    .orElseThrow(() -> ApiException.badRequest("No user prompt found before message"));

            ModelInfo model = models.requireUsable(target.modelId());
            TaskSpec taskSpec = loadTaskSpec(u, conv.promptId());
            ResponseDetail detail = ResponseDetail.parse(detailRaw != null ? detailRaw : target.responseDetail());
            String outFmt = normalizeOutputFormat(outFmtRaw != null ? outFmtRaw : target.outputFormat(), taskSpec.outputFormat());
            boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
            int timeoutSec = Math.max(10, settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60));
            int maxOutSetting = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);

            boolean includeMemories = !conv.temporary() && memoryService.isMemoryEnabled(u.id());
            List<MemoryItem> allowedMemories = includeMemories
                    ? memoryService.listActiveMemories(u.id(), taskSpec.memoryTypes(), false, true)
                    : List.of();
            boolean isFinance = "finance".equalsIgnoreCase(taskSpec.category());
            List<FinanceField> finFields = isFinance ? memoryService.listFinanceFields() : List.of();
            Map<String, FinanceField> finMap = isFinance ? memoryService.financeFieldMap() : Map.of();
            List<FinanceFact> finFacts = (isFinance && includeMemories) ? memoryService.listActiveFinanceFacts(u.id(), false) : List.of();
            List<ComputedMetric> metrics = (isFinance && includeMemories) ? FinanceCalculator.computeAll(finFacts, finMap) : List.of();
            JsonNode activeSchema = resolveSchema(outFmt, taskSpec.outputSchema(), false);

            sse.send(Map.of("type", "start", "conversationId", conv.id(), "retryMessageId", failedMessageId, "modelId", model.id()));
            AskMessageDto updated = runSingleModelCall(
                    u, conv.id(), userTurn.id(), model, taskSpec, detail, outFmt, activeSchema,
                    allowedMemories, includeMemories, metrics, finFields, finFacts, allMsgs, collectUserTexts(allMsgs),
                    userTurn.content(), null, null, demo, timeoutSec, maxOutSetting,
                    2, failedMessageId, sse, true);

            sse.send(Map.of("type", "done", "conversationId", conv.id(), "message", updated, "messages", List.of(updated)));
            sse.complete();
        } catch (Exception e) {
            sse.send(Map.of("type", "error", "error", friendlyError(e)));
            sse.complete();
        }
    }

    private AskMessageDto runSingleModelCall(
            AuthUser u, long convId, long userMsgId, ModelInfo model, TaskSpec taskSpec,
            ResponseDetail detail, String outFmt, JsonNode activeSchema,
            List<MemoryItem> allowedMemories, boolean includeMemories,
            List<ComputedMetric> metrics, List<FinanceField> finFields, List<FinanceFact> finFacts,
            List<AskMessageDto> allMsgs, List<String> userTexts, String question,
            String clarifyKey, String clarifyQuestion, boolean demo,
            int timeoutSec, int maxOutSetting, int attempt, Long replaceMessageId,
            SseStreams.Session sse, boolean singleModelStream) {

        sse.send(Map.of(
                "type", "model_start",
                "modelId", model.id(),
                "displayName", model.displayName(),
                "providerCode", model.providerCode(),
                "modelIdentifier", model.modelIdentifier()
        ));

        int maxOut = ResponseDetail.computeMaxOutputTokens(detail, outFmt, model.maxOutputTokens(),
                maxOutSetting, ResponseDetail.isThinkingModel(model, false), ResponseDetail.REASONING_ALLOWANCE_TOKENS);
        List<ChatMessage> modelHistory = MemoryContextAssembler.buildModelPriorHistory(allMsgs, model.id(), userMsgId);
        MemoryContextAssembler.Assembled assembled = MemoryContextAssembler.assemble(
                taskSpec.systemInstructions(), taskSpec.category(), allowedMemories, includeMemories,
                metrics, finFields, modelHistory, question, model, maxOut, outFmt, clarifyQuestion);
        String effectiveSystem = ResponseDetail.effectiveSystem(assembled.systemPrompt(), detail, outFmt);

        ProviderRequest pReq = new ProviderRequest(
                model.providerCode(), model.modelIdentifier(), effectiveSystem, assembled.messages(),
                outFmt, activeSchema, maxOut, model.supportsNativeJsonSchema(), model.supportsJsonMode(),
                attempt, null);

        long startNanos = System.nanoTime();
        final Integer[] ttftHolder = {null};
        try {
            ProviderResult res = gateway.callStreaming(pReq, demo, Duration.ofSeconds(timeoutSec),
                    new ModelAdapter.StreamListener() {
                        @Override
                        public void onFirstToken(int ttftMs) {
                            ttftHolder[0] = ttftMs;
                            Map<String, Object> ev = new LinkedHashMap<>();
                            ev.put("type", "ttft");
                            ev.put("modelId", model.id());
                            ev.put("ttftMs", ttftMs);
                            sse.send(ev);
                        }

                        @Override
                        public void onDelta(String chunk) {
                            Map<String, Object> ev = new LinkedHashMap<>();
                            ev.put("type", "delta");
                            ev.put("modelId", model.id());
                            ev.put("delta", chunk);
                            sse.send(ev);
                        }
                    }, new StreamCancellation());
            int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
            Integer ttftMs = ttftHolder[0] != null ? ttftHolder[0] : extractTtft(res.metadata());
            String answer = res.text() == null ? "" : res.text();

            String jsonParseStatus = null;
            String schemaValStatus = null;
            List<String> schemaErrors = List.of();
            if ("JSON".equalsIgnoreCase(outFmt)) {
                JsonValidationService.Result vr = json.validate(answer, activeSchema);
                jsonParseStatus = vr.parseStatus().name();
                schemaValStatus = vr.schemaStatus().name();
                schemaErrors = vr.schemaErrors();
            }

            boolean isFinance = "finance".equalsIgnoreCase(taskSpec.category());
            String textToVerify = answer;
            if ("JSON".equalsIgnoreCase(outFmt)) {
                try {
                    JsonNode jn = Jsons.read(answer);
                    if (jn.hasNonNull("answer")) textToVerify = jn.get("answer").asText();
                } catch (Exception ignored) {}
            }
            VerificationReport verification = isFinance
                    ? FinanceNumberVerifier.verify(textToVerify, finFacts, metrics, userTexts)
                    : new VerificationReport(true, List.of());
            List<Citation> citations = extractCitations(answer, allowedMemories, metrics);
            BigDecimal totalCost = computeCost(model.id(), res.usage());

            long msgId;
            if (replaceMessageId != null) {
                jdbc.sql("""
                        UPDATE ask_messages
                        SET content = ?, response_detail = ?, output_format = ?, status = 'SUCCEEDED',
                            error_message = NULL, structured_output_mode = ?, json_parse_status = ?,
                            schema_validation_status = ?, schema_errors = ?::jsonb, citations = ?::jsonb,
                            verification = ?::jsonb, input_tokens = ?, output_tokens = ?, cost = ?,
                            latency_ms = ?, ttft_ms = ?, provider_metadata = ?::jsonb, is_demo = ?
                        WHERE id = ? AND conversation_id = ?""")
                        .param(answer).param(detail.name()).param(outFmt)
                        .param(res.structuredOutputMode()).param(jsonParseStatus).param(schemaValStatus)
                        .param(Jsons.write(schemaErrors)).param(Jsons.write(citations)).param(Jsons.write(verification))
                        .param(res.usage().inputTokens()).param(res.usage().outputTokens()).param(totalCost)
                        .param(latencyMs).param(ttftMs).param(res.metadata() == null ? null : Jsons.write(res.metadata()))
                        .param(demo).param(replaceMessageId).param(convId).update();
                msgId = replaceMessageId;
            } else {
                msgId = jdbc.sql("""
                        INSERT INTO ask_messages (
                            conversation_id, role, model_id, content, response_detail, output_format,
                            status, structured_output_mode, json_parse_status, schema_validation_status,
                            schema_errors, clarify_key, citations, verification, memory_events,
                            input_tokens, output_tokens, cost, latency_ms, ttft_ms, provider_metadata, is_demo
                        ) VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?::jsonb,?::jsonb,?::jsonb,?,?,?,?,?,?::jsonb,?)
                        RETURNING id""")
                        .param(convId).param("ASSISTANT").param(model.id()).param(answer).param(detail.name()).param(outFmt)
                        .param("SUCCEEDED").param(res.structuredOutputMode()).param(jsonParseStatus).param(schemaValStatus)
                        .param(Jsons.write(schemaErrors)).param(clarifyKey).param(Jsons.write(citations)).param(Jsons.write(verification))
                        .param("[]").param(res.usage().inputTokens()).param(res.usage().outputTokens())
                        .param(totalCost).param(latencyMs).param(ttftMs)
                        .param(res.metadata() == null ? null : Jsons.write(res.metadata())).param(demo)
                        .query(Long.class).single();
            }

            try {
                usage.recordAskMessage(u.id(), model.id(), taskSpec.promptId(), msgId, res.usage());
            } catch (RuntimeException ex) {
                log.warn("Ask usage recording failed for message {}: {}", msgId, ex.toString());
            }

            AskMessageDto saved = getMessageById(convId, msgId);
            sse.send(Map.of("type", "model_done", "modelId", model.id(), "message", saved));
            return saved;
        } catch (Exception e) {
            int latencyMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
            String status = (e instanceof ProviderException pe && pe.type() == ProviderException.Type.TIMEOUT)
                    ? "TIMEOUT" : "FAILED";
            String err = friendlyError(e);
            long msgId;
            if (replaceMessageId != null) {
                jdbc.sql("""
                        UPDATE ask_messages
                        SET status = ?, error_message = ?, latency_ms = ?, content = '', cost = 0
                        WHERE id = ? AND conversation_id = ?""")
                        .param(status).param(err).param(latencyMs).param(replaceMessageId).param(convId).update();
                msgId = replaceMessageId;
            } else {
                msgId = jdbc.sql("""
                        INSERT INTO ask_messages (
                            conversation_id, role, model_id, content, response_detail, output_format,
                            status, error_message, citations, memory_events, cost, latency_ms, is_demo
                        ) VALUES (?,?,?,?,?,?,?,?,'[]'::jsonb,'[]'::jsonb,0,?,?) RETURNING id""")
                        .param(convId).param("ASSISTANT").param(model.id()).param("").param(detail.name()).param(outFmt)
                        .param(status).param(err).param(latencyMs).param(demo)
                        .query(Long.class).single();
            }
            AskMessageDto failed = getMessageById(convId, msgId);
            sse.send(Map.of("type", "model_error", "modelId", model.id(), "status", status, "error", err, "message", failed));
            return failed;
        }
    }

    // ------------------------------------------------------------------ Answer Feedback (Rating -> Improvements)

    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskMessageDto rateMessage(AuthUser u, long messageId, Integer vote) {
        if (vote != null && vote != 1 && vote != -1) {
            throw ApiException.badRequest("vote must be 1, -1, or null");
        }
        record MsgInfo(long convId, Long promptId, Long modelId, String answer, String role, long ownerId, long wsId) {}
        MsgInfo info = jdbc.sql("""
                SELECT am.conversation_id, ac.prompt_id, am.model_id, am.content, am.role, ac.user_id, ac.workspace_id
                FROM ask_messages am
                JOIN ask_conversations ac ON ac.id = am.conversation_id
                WHERE am.id = ?""")
                .param(messageId)
                .query((rs, i) -> new MsgInfo(
                        rs.getLong(1), (Long) rs.getObject(2), (Long) rs.getObject(3),
                        rs.getString(4), rs.getString(5), rs.getLong(6), rs.getLong(7)))
                .optional()
                .orElseThrow(() -> ApiException.notFound("Ask message"));

        if (info.ownerId() != u.id() || info.wsId() != u.workspaceId() || !"ASSISTANT".equals(info.role())) {
            throw ApiException.notFound("Ask message");
        }

        jdbc.sql("UPDATE ask_messages SET rating = ? WHERE id = ?").param(vote).param(messageId).update();
        jdbc.sql("DELETE FROM compare_feedback WHERE ask_message_id = ? AND user_id = ?").param(messageId).param(u.id()).update();

        if (vote != null && info.modelId() != null) {
            String prevQuestion = jdbc.sql("""
                    SELECT content FROM ask_messages
                    WHERE conversation_id = ? AND role = 'USER' AND id < ?
                    ORDER BY id DESC LIMIT 1""")
                    .param(info.convId()).param(messageId).query(String.class).optional().orElse("");
            Long versionId = info.promptId() == null ? null : jdbc.sql("SELECT current_version_id FROM prompts WHERE id = ?")
                    .param(info.promptId()).query(Long.class).optional().orElse(null);
            jdbc.sql("""
                    INSERT INTO compare_feedback (
                        workspace_id, ask_message_id, user_id, model_id, prompt_id, prompt_version_id,
                        system_prompt_snapshot, question_snapshot, answer_snapshot, vote
                    ) VALUES (?,?,?,?,?,?,'',?,?,?)""")
                    .param(u.workspaceId()).param(messageId).param(u.id()).param(info.modelId())
                    .param(info.promptId()).param(versionId)
                    .param(prevQuestion).param(info.answer() == null ? "" : info.answer()).param(vote)
                    .update();
        }
        return getMessageById(info.convId(), messageId);
    }

    public record JudgeTurnResponse(Long bestModelId, String summary, boolean demo, String judgeModelName,
                                    List<com.promptlab.compare.CompareJudge.Rating> ratings) {
        public JudgeTurnResponse(Long bestModelId, String summary, boolean demo,
                                 List<com.promptlab.compare.CompareJudge.Rating> ratings) {
            this(bestModelId, summary, demo, null, ratings);
        }
    }

    /** Uses anonymised/shuffled CompareJudge to rank 2-4 side-by-side Ask replies against an explicit/default rubric. */
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public JudgeTurnResponse judgeTurn(AuthUser u, long conversationId, long userMessageId, Long judgeModelId, String rubric) {
        requireOwnedConversation(u, conversationId);
        List<AskMessageDto> all = listMessages(conversationId);
        AskMessageDto questionMsg = all.stream()
                .filter(m -> m.id() == userMessageId && "USER".equals(m.role()))
                .findFirst().orElseThrow(() -> ApiException.notFound("User turn"));
        List<AskMessageDto> answers = new ArrayList<>();
        for (AskMessageDto m : all) {
            if (m.id() <= userMessageId) continue;
            if ("USER".equals(m.role())) break;
            if ("ASSISTANT".equals(m.role()) && "SUCCEEDED".equalsIgnoreCase(m.status()) && m.modelId() != null) {
                answers.add(m);
            }
        }
        if (answers.size() < 2) {
            throw ApiException.badRequest("Need at least 2 succeeded model replies on this turn to judge");
        }
        ModelInfo judge = resolveJudgeModel(u, judgeModelId, answers);
        boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
        int timeout = Math.max(10, settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60));

        List<com.promptlab.compare.CompareJudge.Candidate> ordered = com.promptlab.compare.CompareJudge.shuffled(
                answers.stream().map(a -> new com.promptlab.compare.CompareJudge.Candidate(a.modelId(), a.content())).toList(),
                userMessageId);
        List<String> earlier = all.stream()
                .filter(m -> "USER".equals(m.role()) && m.id() < userMessageId)
                .map(AskMessageDto::content)
                .toList();
        String sys = com.promptlab.compare.CompareJudge.SYSTEM
                + (rubric != null && !rubric.isBlank() ? "\nAdditional user rubric: " + rubric.trim() : "");
        JsonNode schema = com.promptlab.compare.CompareJudge.schema(ordered.size());
        ProviderRequest req = new ProviderRequest(
                judge.providerCode(), judge.modelIdentifier(), sys,
                List.of(ChatMessage.user(com.promptlab.compare.CompareJudge.userMessage(earlier, questionMsg.content(), ordered))),
                "JSON", schema, Math.min(judge.maxOutputTokens(), 600),
                judge.supportsNativeJsonSchema(), judge.supportsJsonMode(), 1, null);
        ProviderResult res = gateway.call(req, demo, Duration.ofSeconds(timeout));
        try {
            usage.recordOther(u.id(), judge.id(), "PROMPT_IMPROVEMENT", res.usage());
        } catch (RuntimeException ex) {
            log.warn("Failed to record Ask judge usage: {}", ex.toString());
        }
        com.promptlab.compare.CompareJudge.Verdict verdict;
        if (res.demo()) {
            verdict = com.promptlab.compare.CompareJudge.simulated(ordered, userMessageId);
        } else {
            JsonValidationService.Result parsed = json.validate(res.text(), schema);
            verdict = com.promptlab.compare.CompareJudge.parse(parsed.parsed(), ordered);
        }
        return new JudgeTurnResponse(verdict.bestKey(), verdict.summary(), res.demo(), judge.displayName(), verdict.ratings());
    }

    private ModelInfo resolveJudgeModel(AuthUser u, Long explicitJudgeModelId, List<AskMessageDto> answers) {
        if (explicitJudgeModelId != null) {
            return models.requireUsable(explicitJudgeModelId);
        }
        String configured = settings.get(u.workspaceId(), "ask.judge_model_id", "auto");
        if (configured != null && !"auto".equalsIgnoreCase(configured.trim())) {
            try {
                long mid = Long.parseLong(configured.trim());
                return models.requireUsable(mid);
            } catch (RuntimeException ignored) {
                // Fall back to cheapest usable if configured model was disabled/deleted
            }
        }
        return extractionService.cheapestEnabledModel()
                .orElseGet(() -> models.requireUsable(answers.get(0).modelId()));
    }

    // ------------------------------------------------------------------ Helpers

    private List<ModelInfo> resolveModels(List<Long> modelIds, Long singleModelId, Long convDefaultId) {
        List<Long> raw = new ArrayList<>();
        if (modelIds != null) {
            for (Long id : modelIds) {
                if (id != null && !raw.contains(id)) raw.add(id);
            }
        }
        if (raw.isEmpty() && singleModelId != null) raw.add(singleModelId);
        if (raw.isEmpty() && convDefaultId != null) raw.add(convDefaultId);
        if (raw.isEmpty()) {
            ModelInfo first = models.list(true).stream().findFirst()
                    .orElseThrow(() -> ApiException.badRequest("No usable models are enabled"));
            return List.of(first);
        }
        if (raw.size() > 4) {
            throw ApiException.badRequest("Select at most 4 models per Ask turn");
        }
        return raw.stream().map(models::requireUsable).toList();
    }

    private UserTurn resolveOrInsertUserTurn(AskConversationSummary conv, ModelInfo primaryModel,
                                             ResponseDetail detail, String outFmt,
                                             String content, boolean replyToLast) {
        if (replyToLast && (content == null || content.isBlank())) {
            record Row(long id, String content) {}
            Row last = jdbc.sql("""
                    SELECT id, content FROM ask_messages
                    WHERE conversation_id = ? AND role = 'USER'
                    ORDER BY id DESC LIMIT 1""")
                    .param(conv.id()).query((rs, i) -> new Row(rs.getLong(1), rs.getString(2)))
                    .optional().orElseThrow(() -> ApiException.badRequest("No user message to answer"));
            long total = jdbc.sql("SELECT COUNT(*) FROM ask_messages WHERE conversation_id = ?").param(conv.id()).query(Long.class).single();
            return new UserTurn(last.id(), last.content(), total == 1);
        }
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.isEmpty()) throw ApiException.badRequest("Message content is required");
        long userMsgId = jdbc.sql("""
                INSERT INTO ask_messages (conversation_id, role, content, response_detail, output_format)
                VALUES (?, 'USER', ?, ?, ?) RETURNING id""")
                .param(conv.id()).param(trimmed).param(detail.name()).param(outFmt).query(Long.class).single();
        jdbc.sql("UPDATE ask_conversations SET model_id = ?, updated_at = now() WHERE id = ?")
                .param(primaryModel.id()).param(conv.id()).update();
        return new UserTurn(userMsgId, trimmed, false);
    }

    private boolean shouldTriggerAsyncMemory(long userId, boolean temporary, boolean assistantWrite,
                                             String userText, boolean isFirstFormMessage) {
        if (temporary || !assistantWrite || userText == null || userText.isBlank()) return false;
        if (!memoryService.isMemoryEnabled(userId)) return false;
        return MemorySafetyFilter.containsSecret(userText)
                || MemoryExtractor.shouldRunExtractor(userText, memoryService.listMemoryKeys(), memoryService.listFinanceFields());
    }

    private List<MemoryEvent> persistFormMemories(AuthUser u, String assistantName,
                                                    List<PromptVariable> vars, Map<String, String> values) {
        if (!memoryService.isMemoryEnabled(u.id())) return List.of();
        Map<String, MemoryKey> kmap = memoryService.allKeyMap();
        List<MemoryEvent> events = new ArrayList<>();
        for (PromptVariable v : vars) {
            if (v.factKey() == null || v.factKey().isBlank()) continue;
            String raw = values.get(v.name());
            if (raw == null || raw.isBlank()) continue;
            if (MemorySafetyFilter.containsSecret(raw)) {
                events.add(new MemoryEvent("SAFETY_SKIP", null, null, "OTHER", v.factKey(), v.effectiveLabel(),
                        "For your safety I didn't save that", 1.0, null, null, "CLEAR", true));
                continue;
            }
            MemoryKey def = kmap.get(v.factKey());
            String type = def != null ? def.memoryType() : "FINANCE";
            String defPeriod = def != null ? def.defaultPeriod() : "NONE";
            MemoryValue mv = "FINANCE".equalsIgnoreCase(type)
                    ? MemoryValue.fromFactValue(FinanceParser.parse(raw, defPeriod))
                    : new MemoryValue(null, null, "NONE", raw.trim());
            try {
                var out = memoryService.upsertMemory(u.id(), u.workspaceId(), type, v.factKey(), raw.trim(), mv,
                        "CLEAR", def != null && def.sensitive(), "FORM", null, null, assistantName, raw.trim(), 1.0);
                if (out.outcome() != FinanceExtractor.ReconcileOutcome.SKIP) {
                    events.add(new MemoryEvent(
                            "SAVED", out.memory().id(), out.previousMemoryId(), out.memory().type(),
                            out.memory().key(), out.memory().label(),
                            "Memory updated: " + out.memory().text(), 1.0, raw, mv.period(), "CLEAR",
                            out.memory().sensitive()));
                }
            } catch (RuntimeException e) {
                log.debug("Skipping form memory {}: {}", v.factKey(), e.getMessage());
            }
        }
        return events;
    }

    private TaskSpec loadTaskSpec(AuthUser u, Long promptId) {
        if (promptId == null) {
            return new TaskSpec(null, "General assistant", "Other",
                    "You are a helpful assistant. Answer from confirmed user memories [M...] and general knowledge.",
                    "TEXT", null, List.of("PROFILE", "PREFERENCE"), true);
        }
        PromptService.Prompt p = requireApprovedPrompt(u, promptId);
        PromptService.Version v = p.currentVersion();
        return new TaskSpec(
                promptId, p.name(), p.category(),
                v == null ? "" : v.systemInstructions(),
                v == null ? "TEXT" : v.outputFormat(),
                v == null ? null : v.outputSchema(),
                p.memoryTypes(),
                p.memoryWrite());
    }

    private PromptService.Prompt requireApprovedPrompt(AuthUser u, long promptId) {
        PromptService.Prompt p = prompts.get(u, promptId);
        if (p.status() != PromptService.Status.APPROVED) {
            throw ApiException.badRequest("Only APPROVED assistants can be used in Ask");
        }
        return p;
    }

    private AskConversationSummary requireOwnedConversation(AuthUser u, long conversationId) {
        return jdbc.sql("""
                SELECT ac.id, ac.user_id, ac.prompt_id, p.name AS prompt_name, p.category AS prompt_category,
                       p.icon AS prompt_icon, ac.model_id, m.display_name AS model_display_name,
                       ac.title, ac.temporary, ac.pinned, ac.created_at, ac.updated_at,
                       COALESCE((SELECT SUM(COALESCE(am.input_tokens, 0)) FROM ask_messages am WHERE am.conversation_id = ac.id), 0) AS sum_in,
                       COALESCE((SELECT SUM(COALESCE(am.output_tokens, 0)) FROM ask_messages am WHERE am.conversation_id = ac.id), 0) AS sum_out,
                       COALESCE((SELECT SUM(COALESCE(am.cost, 0)) FROM ask_messages am WHERE am.conversation_id = ac.id), 0) AS sum_cost
                FROM ask_conversations ac
                LEFT JOIN prompts p ON p.id = ac.prompt_id
                LEFT JOIN models m ON m.id = ac.model_id
                WHERE ac.id = ? AND ac.user_id = ? AND ac.workspace_id = ?""")
                .param(conversationId).param(u.id()).param(u.workspaceId())
                .query((rs, i) -> new AskConversationSummary(
                        rs.getLong("id"), rs.getLong("user_id"),
                        (Long) rs.getObject("prompt_id"), rs.getString("prompt_name"),
                        rs.getString("prompt_category"), rs.getString("prompt_icon"),
                        (Long) rs.getObject("model_id"), rs.getString("model_display_name"),
                        rs.getString("title"), rs.getBoolean("temporary"), rs.getBoolean("pinned"),
                        rs.getInt("sum_in"), rs.getInt("sum_out"), rs.getBigDecimal("sum_cost"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class),
                        List.of()))
                .optional()
                // Strict privacy: 404 for anyone else including ADMIN
                .orElseThrow(() -> ApiException.notFound("Ask conversation"));
    }

    private List<AskMessageDto> listMessages(long conversationId) {
        return jdbc.sql("""
                SELECT am.id, am.conversation_id, am.role, am.model_id, m.display_name AS model_display_name,
                       m.provider_code, m.model_identifier, am.content, am.response_detail, am.output_format,
                       am.status, am.error_message, am.structured_output_mode, am.json_parse_status,
                       am.schema_validation_status, am.schema_errors::text AS schema_errors_json,
                       am.clarify_key, am.citations::text AS citations_json,
                       am.verification::text AS verification_json, am.memory_events::text AS memory_events_json,
                       am.input_tokens, am.output_tokens, am.cost, am.latency_ms, am.ttft_ms, am.rating,
                       am.is_demo, am.created_at
                FROM ask_messages am
                LEFT JOIN models m ON m.id = am.model_id
                WHERE am.conversation_id = ?
                ORDER BY am.id ASC""")
                .param(conversationId)
                .query((rs, i) -> mapMessage(rs))
                .list();
    }

    private AskMessageDto getMessageById(long conversationId, long messageId) {
        return listMessages(conversationId).stream()
                .filter(m -> m.id() == messageId).findFirst()
                .orElseThrow(() -> ApiException.notFound("Ask message"));
    }

    private AskMessageDto mapMessage(java.sql.ResultSet rs) throws java.sql.SQLException {
        String content = rs.getString("content");
        JsonNode rawJson = null;
        if ("ASSISTANT".equals(rs.getString("role")) && content != null && content.trim().startsWith("{")) {
            try { rawJson = Jsons.read(content.trim()); } catch (Exception ignored) {}
        }
        Number ratingVal = (Number) rs.getObject("rating");
        Boolean ratingBool = ratingVal == null ? null : ratingVal.intValue() > 0;
        return new AskMessageDto(
                rs.getLong("id"), rs.getLong("conversation_id"), rs.getString("role"),
                (Long) rs.getObject("model_id"), rs.getString("model_display_name"),
                rs.getString("provider_code"), rs.getString("model_identifier"),
                content, rs.getString("response_detail"), rs.getString("output_format"),
                rs.getString("status"), rs.getString("error_message"),
                rs.getString("structured_output_mode"), rs.getString("json_parse_status"),
                rs.getString("schema_validation_status"), parseErrors(rs.getString("schema_errors_json")),
                rs.getString("clarify_key"), parseCitations(rs.getString("citations_json")),
                parseVerification(rs.getString("verification_json")),
                MemoryService.parseMemoryEvents(rs.getString("memory_events_json")),
                (Integer) rs.getObject("input_tokens"), (Integer) rs.getObject("output_tokens"),
                rs.getBigDecimal("cost"), (Integer) rs.getObject("latency_ms"),
                (Integer) rs.getObject("ttft_ms"), ratingBool,
                rs.getBoolean("is_demo"), rawJson, rs.getObject("created_at", OffsetDateTime.class));
    }

    private static String normalizeOutputFormat(String requested, String fallback) {
        String raw = requested != null && !requested.isBlank() ? requested : fallback;
        return "JSON".equalsIgnoreCase(raw) ? "JSON" : "TEXT";
    }

    private static JsonNode resolveSchema(String outFmt, JsonNode promptSchema, boolean includeFollowUp) {
        if (!"JSON".equalsIgnoreCase(outFmt)) return null;
        ObjectNode base;
        if (promptSchema != null && !promptSchema.isNull() && promptSchema.isObject()) {
            base = (ObjectNode) promptSchema.deepCopy();
        } else {
            base = Jsons.MAPPER.createObjectNode();
            base.put("type", "object");
            base.put("additionalProperties", false);
            ObjectNode props = base.putObject("properties");
            props.putObject("answer").put("type", "string");
            props.putObject("key_points").put("type", "array").putObject("items").put("type", "string");
            props.putObject("confidence").put("type", "number").put("minimum", 0).put("maximum", 1);
            props.putObject("used_memories").put("type", "array").putObject("items").put("type", "string");
            base.putArray("required").add("answer").add("key_points").add("confidence").add("used_memories");
        }
        if (includeFollowUp) {
            ObjectNode props = base.withObject("properties");
            if (!props.has("follow_up_question")) {
                props.putObject("follow_up_question").put("type", "string");
            }
        }
        return base;
    }

    private static List<Citation> extractCitations(String answer, List<MemoryItem> memories, List<ComputedMetric> metrics) {
        if (answer == null || answer.isBlank()) return List.of();
        Map<Long, MemoryItem> memMap = new LinkedHashMap<>();
        for (MemoryItem m : memories) memMap.put(m.id(), m);
        Map<String, ComputedMetric> metricMap = new LinkedHashMap<>();
        for (ComputedMetric m : metrics) metricMap.put(m.id(), m);

        Map<String, Citation> out = new LinkedHashMap<>();
        Matcher m = CITATION_TAG.matcher(answer);
        while (m.find()) {
            String kind = m.group(1);
            String num = m.group(2);
            String refId = kind + num;
            if (out.containsKey(refId)) continue;
            if ("M".equals(kind) || "F".equals(kind)) {
                try {
                    long mid = Long.parseLong(num);
                    MemoryItem item = memMap.get(mid);
                    if (item != null) {
                        String date = item.createdAt() == null ? "" : ", " + SHORT_DATE.format(item.createdAt());
                        out.put(refId, new Citation(refId, "FACT", item.label(),
                                "from " + item.source().toLowerCase(Locale.ROOT) + date, item.id(), item.key()));
                    }
                } catch (NumberFormatException ignored) {}
            } else if ("C".equals(kind)) {
                ComputedMetric cm = metricMap.get(refId);
                if (cm != null) {
                    out.put(refId, new Citation(refId, "CALCULATED", cm.label(), "calculated", null, null));
                }
            }
        }
        return List.copyOf(out.values());
    }

    private BigDecimal computeCost(long modelId, TokenUsage u) {
        if (u == null) return BigDecimal.ZERO;
        Optional<Pricing> p = models.activePricing(modelId);
        return p.map(pr -> CostCalculator.calculate(pr, u).totalCost()).orElse(BigDecimal.ZERO);
    }

    private static Integer extractTtft(Map<String, Object> metadata) {
        if (metadata == null) return null;
        Object val = metadata.get("ttftMs");
        return val instanceof Number n ? n.intValue() : null;
    }

    private static List<String> collectUserTexts(List<AskMessageDto> allMsgs) {
        return allMsgs.stream().filter(m -> "USER".equals(m.role())).map(AskMessageDto::content).toList();
    }

    private static List<Citation> parseCitations(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try { return Jsons.MAPPER.readValue(raw, CITATIONS_TYPE); } catch (Exception e) { return List.of(); }
    }

    private static List<String> parseErrors(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try { return Jsons.MAPPER.readValue(raw, ERRORS_TYPE); } catch (Exception e) { return List.of(); }
    }

    private static VerificationReport parseVerification(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Jsons.MAPPER.readValue(raw, VerificationReport.class); } catch (Exception e) { return null; }
    }

    private static String buildTitle(String promptName, Map<String, String> values, String resolvedUser) {
        String q = values.get("question");
        String candidate = (q != null && !q.isBlank()) ? q : (promptName != null ? promptName : resolvedUser);
        if (candidate == null || candidate.isBlank()) return "Ask chat";
        String oneLine = candidate.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 100 ? oneLine : oneLine.substring(0, 97) + "...";
    }

    private static String friendlyError(Exception e) {
        if (e instanceof ApiException ae) return ae.getMessage();
        return e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : "Unable to generate response right now.";
    }
}
