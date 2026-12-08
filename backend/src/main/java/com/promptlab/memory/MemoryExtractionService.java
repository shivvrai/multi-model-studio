package com.promptlab.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.Jsons;
import com.promptlab.finance.FinanceExtractor;
import com.promptlab.finance.FinanceModels.FinanceFact;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.finance.FinanceParser;
import com.promptlab.memory.MemoryModels.MemoryEvent;
import com.promptlab.memory.MemoryModels.MemoryItem;
import com.promptlab.memory.MemoryModels.MemoryKey;
import com.promptlab.memory.MemoryModels.MemoryValue;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.models.Pricing;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.ProviderGateway;
import com.promptlab.providers.ProviderRequest;
import com.promptlab.providers.ProviderResult;
import com.promptlab.usage.UsageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Array;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * General ChatGPT-style async memory extraction running after Ask turns finish streaming:
 * - Respects user's memory_enabled setting, conversation temporary flag, and assistant memory_write setting
 * - Blocks passwords/OTPs/CVVs/card numbers/bank accounts and masks PAN/Aadhaar
 * - Uses deterministic general extractor in DEMO mode, cheapest enabled model with JSON schema in LIVE mode
 * - Records MEMORY_EXTRACTION token/cost usage & workspace-only skip counters (OTHER/HYPOTHETICAL)
 * - Stores confirmation / suggestion / undo / forget chips on user message (and mirrored on single reply if queried)
 */
@Service
public class MemoryExtractionService {
    private static final Logger log = LoggerFactory.getLogger(MemoryExtractionService.class);

    private final JdbcClient jdbc;
    private final MemoryService memoryService;
    private final ModelRegistryService models;
    private final ProviderGateway gateway;
    private final UsageService usage;
    private final Set<Long> pendingIds = ConcurrentHashMap.newKeySet();

    public MemoryExtractionService(JdbcClient jdbc, MemoryService memoryService, ModelRegistryService models,
                                   ProviderGateway gateway, UsageService usage) {
        this.jdbc = jdbc;
        this.memoryService = memoryService;
        this.models = models;
        this.gateway = gateway;
        this.usage = usage;
    }

    public void markPending(long messageId) {
        pendingIds.add(messageId);
    }

    public boolean isPending(long messageId) {
        return pendingIds.contains(messageId);
    }

    @Async
    public CompletableFuture<List<MemoryEvent>> extractAsync(
            long userId, long workspaceId, long conversationId, long userMessageId,
            List<Long> assistantMessageIds, String assistantName, boolean temporaryChat,
            boolean assistantMemoryWrite, String userText, boolean demoMode) {
        try {
            return CompletableFuture.completedFuture(extractSync(
                    userId, workspaceId, conversationId, userMessageId, assistantMessageIds,
                    assistantName, temporaryChat, assistantMemoryWrite, userText, demoMode));
        } finally {
            pendingIds.remove(userMessageId);
            if (assistantMessageIds != null) assistantMessageIds.forEach(pendingIds::remove);
        }
    }

    public List<MemoryEvent> extractSync(
            long userId, long workspaceId, long conversationId, long userMessageId,
            List<Long> assistantMessageIds, String assistantName, boolean temporaryChat,
            boolean assistantMemoryWrite, String userText, boolean demoMode) {
        if (userText == null || userText.isBlank()) return List.of();
        if (temporaryChat || !assistantMemoryWrite || !memoryService.isMemoryEnabled(userId)) {
            return List.of();
        }
        if (MemorySafetyFilter.containsSecret(userText)) {
            List<MemoryEvent> warn = List.of(new MemoryEvent(
                    "SAFETY_SKIP", null, null, "OTHER", "safety_notice", "Safety notice",
                    "For your safety I didn't save that", 1.0, null, null, "CLEAR", true));
            saveEventsOnTurnMessages(userMessageId, assistantMessageIds, warn);
            return warn;
        }

        List<MemoryKey> memKeys = memoryService.listMemoryKeys();
        List<FinanceField> finFields = memoryService.listFinanceFields();
        if (!MemoryExtractor.shouldRunExtractor(userText, memKeys, finFields)) {
            return List.of();
        }

        MemoryExtractor.ExtractionPlan plan = demoMode
                ? MemoryExtractor.extractDeterministic(userText, memKeys, finFields)
                : extractViaCheapestModel(userId, userText, memKeys, finFields);

        List<MemoryEvent> events = new ArrayList<>();

        // Handle "forget that" / "don't remember this" -> undo memories saved on previous user turn of this conversation
        if (plan.forgetLastTurn()) {
            events.addAll(forgetPreviousTurnMemories(userId, conversationId, userMessageId));
        }

        Map<String, MemoryKey> allKeys = memoryService.allKeyMap();
        Map<String, FinanceField> finMap = memoryService.financeFieldMap();
        List<MemoryItem> activeAll = memoryService.listActiveMemories(userId, null, false, true);
        List<FinanceFact> activeFinance = memoryService.listActiveFinanceFacts(userId, false);
        Map<String, MemoryItem> clearByKey = new LinkedHashMap<>();
        for (MemoryItem m : activeAll) {
            if ("CLEAR".equalsIgnoreCase(m.clarity())) clearByKey.put(m.key(), m);
        }

        for (MemoryExtractor.Candidate c : plan.candidates()) {
            try {
                if (c.subject() == MemoryExtractor.Subject.OTHER || c.subject() == MemoryExtractor.Subject.HYPOTHETICAL) {
                    memoryService.recordSkipStat(workspaceId, c.subject().name());
                    continue;
                }
                if (MemorySafetyFilter.containsSecret(c.quote()) || MemorySafetyFilter.containsSecret(c.text())) {
                    events.add(new MemoryEvent("SAFETY_SKIP", null, null, "OTHER", "safety_notice", "Safety notice",
                            "For your safety I didn't save that", 1.0, null, null, "CLEAR", true));
                    continue;
                }
                if (c.deleteSignal()) {
                    Optional<MemoryItem> deleted = memoryService.deleteActiveByKey(userId, c.key());
                    if (deleted.isPresent()) {
                        MemoryItem d = deleted.get();
                        events.add(new MemoryEvent("FORGOT", d.id(), null, d.type(), d.key(), d.label(),
                                "Forgot: " + d.label(), 0.95, d.text(), "NONE", "CLEAR", d.sensitive()));
                    }
                    continue;
                }

                MemoryKey def = allKeys.get(c.key());
                String label = def != null ? def.label() : MemoryExtractor.humanizeKey(c.key());

                if (c.tense() == MemoryExtractor.Tense.PAST) {
                    memoryService.recordPastMemory(userId, workspaceId, c.type(), c.key(), c.text(), c.value(),
                            conversationId, userMessageId, assistantName, c.quote(), c.confidence());
                    continue;
                }

                // Sensitive category (HEALTH, religion, politics, sexuality, caste): NEVER store unless user explicitly asked ("remember this")
                if (c.sensitiveCategory() && !c.explicitRemember()) {
                    events.add(new MemoryEvent(
                            "SUGGESTED", null, null, c.type(), c.key(), label,
                            "Remember sensitive note (" + label + "): " + c.text() + "?",
                            c.confidence(), c.value().text() != null ? c.value().text() : c.text(),
                            c.value().period(), "CLEAR", true));
                    continue;
                }

                MemoryItem existingClear = clearByKey.get(c.key());

                // Trust order: FORM / MANUAL beats unsolicited CHAT within tolerance / identical normalized meaning
                if (existingClear != null && !c.changeSignal()
                        && ("FORM".equalsIgnoreCase(existingClear.source()) || "MANUAL".equalsIgnoreCase(existingClear.source()))) {
                    if ("FINANCE".equalsIgnoreCase(c.type())) {
                        String defPeriod = def != null ? def.defaultPeriod() : "NONE";
                        if (FinanceExtractor.withinTolerancePercent(c.value().toFactValue(), existingClear.value().toFactValue(), defPeriod, 0.05)) {
                            continue;
                        }
                    } else if (MemoryService.reconcileValues(existingClear, c.value(), c.text()) == FinanceExtractor.ReconcileOutcome.SKIP) {
                        continue;
                    }
                }

                boolean tooExtreme = "FINANCE".equalsIgnoreCase(c.type())
                        && FinanceExtractor.failsTenXSanityCheck(c.value().toFactValue(), activeFinance, c.key(), finMap);
                boolean realConflict = existingClear != null
                        && !c.changeSignal()
                        && MemoryService.reconcileValues(existingClear, c.value(), c.text()) == FinanceExtractor.ReconcileOutcome.UPDATE;

                String effectiveClarity = (tooExtreme || realConflict
                        || c.subject() == MemoryExtractor.Subject.UNCLEAR
                        || c.clarity() == MemoryExtractor.Clarity.VAGUE) ? "VAGUE" : "CLEAR";

                if ("VAGUE".equals(effectiveClarity)) {
                    var outcome = memoryService.upsertMemory(userId, workspaceId, c.type(), c.key(), c.text(), c.value(),
                            "VAGUE", c.sensitiveCategory(), "CHAT", conversationId, userMessageId, assistantName,
                            c.quote(), Math.min(c.confidence(), 0.75));
                    if (outcome.outcome() == FinanceExtractor.ReconcileOutcome.SKIP) continue;
                    MemoryItem saved = outcome.memory();
                    String chip = tooExtreme
                            ? "Needs confirmation (unusually large): " + saved.text()
                            : "Needs confirmation: " + saved.text();
                    events.add(new MemoryEvent(
                            "VAGUE", saved.id(), outcome.previousMemoryId(), saved.type(), saved.key(), saved.label(),
                            chip, c.confidence(), c.value().text(), c.value().period(), "VAGUE", saved.sensitive()));
                } else if (c.confidence() >= 0.78 || c.explicitRemember()) {
                    var outcome = memoryService.upsertMemory(userId, workspaceId, c.type(), c.key(), c.text(), c.value(),
                            "CLEAR", c.sensitiveCategory(), "CHAT", conversationId, userMessageId, assistantName,
                            c.quote(), c.confidence());
                    if (outcome.outcome() == FinanceExtractor.ReconcileOutcome.SKIP) continue;
                    MemoryItem saved = outcome.memory();
                    events.add(new MemoryEvent(
                            "SAVED", saved.id(), outcome.previousMemoryId(), saved.type(), saved.key(), saved.label(),
                            "Memory updated: " + saved.text(), c.confidence(), c.value().text(),
                            c.value().period(), "CLEAR", saved.sensitive()));
                } else {
                    events.add(new MemoryEvent(
                            "SUGGESTED", null, null, c.type(), c.key(), label,
                            "Remember this: " + c.text() + "?", c.confidence(),
                            c.value().text() != null ? c.value().text() : c.text(),
                            c.value().period(), "CLEAR", c.sensitiveCategory()));
                }
            } catch (RuntimeException e) {
                log.debug("Skipping memory candidate {} for user {}: {}", c.key(), userId, e.getMessage());
            }
        }

        if (!events.isEmpty()) {
            saveEventsOnTurnMessages(userMessageId, assistantMessageIds, events);
        }
        return events;
    }

    private List<MemoryEvent> forgetPreviousTurnMemories(long userId, long conversationId, long currentUserMsgId) {
        List<String> prevJson = jdbc.sql("""
                SELECT memory_events::text
                FROM ask_messages
                WHERE conversation_id = ? AND role = 'USER' AND id < ?
                  AND memory_events IS NOT NULL AND jsonb_array_length(memory_events) > 0
                ORDER BY id DESC LIMIT 1""")
                .param(conversationId).param(currentUserMsgId)
                .query(String.class).list();
        if (prevJson.isEmpty()) return List.of();
        AuthUser actor = new AuthUser(userId, 0L, "", "", "", true, Set.of());
        List<MemoryEvent> out = new ArrayList<>();
        for (MemoryEvent ev : MemoryService.parseMemoryEvents(prevJson.get(0))) {
            Long id = ev.memoryId() != null ? ev.memoryId() : ev.factId();
            if (id != null && ("SAVED".equals(ev.type()) || "VAGUE".equals(ev.type()))) {
                try {
                    memoryService.undoMemory(actor, id);
                    out.add(new MemoryEvent("FORGOT", id, null, ev.memoryType(), ev.key(), ev.label(),
                            "Forgot: " + ev.label(), 1.0, null, "NONE", "CLEAR", ev.sensitive()));
                } catch (RuntimeException ignored) {
                }
            }
        }
        return out;
    }

    /**
     * Checks whether the turn introduces a conflict, 10x sanity outlier, or vague detail needing clarification
     * and records AT MOST ONE key per conversation so the assistant never asks twice about the same topic.
     */
    public record Clarification(String key, String question) {}

    public Optional<Clarification> prepareClarificationQuestion(long userId, long conversationId, String promptCategory, String userText) {
        if (userText == null || userText.isBlank() || !memoryService.isMemoryEnabled(userId)) {
            return Optional.empty();
        }
        if (MemorySafetyFilter.containsSecret(userText)) return Optional.empty();

        List<MemoryKey> memKeys = memoryService.listMemoryKeys();
        List<FinanceField> finFields = memoryService.listFinanceFields();
        if (!MemoryExtractor.shouldRunExtractor(userText, memKeys, finFields)) return Optional.empty();
        MemoryExtractor.ExtractionPlan plan = MemoryExtractor.extractDeterministic(userText, memKeys, finFields);
        if (plan.candidates().isEmpty()) return Optional.empty();

        Set<String> asked = new HashSet<>(loadAskedClarifications(conversationId));
        Map<String, MemoryKey> allKeys = memoryService.allKeyMap();
        Map<String, FinanceField> finMap = memoryService.financeFieldMap();
        List<MemoryItem> activeAll = memoryService.listActiveMemories(userId, null, false, true);
        List<FinanceFact> activeFinance = memoryService.listActiveFinanceFacts(userId, false);
        Map<String, MemoryItem> clearByKey = new LinkedHashMap<>();
        for (MemoryItem m : activeAll) {
            if ("CLEAR".equalsIgnoreCase(m.clarity())) clearByKey.put(m.key(), m);
        }

        String lower = userText.toLowerCase(Locale.ROOT);
        boolean isQuestion = lower.contains("?");
        boolean isFinance = "finance".equalsIgnoreCase(promptCategory);

        for (MemoryExtractor.Candidate c : plan.candidates()) {
            if (c.subject() == MemoryExtractor.Subject.OTHER || c.subject() == MemoryExtractor.Subject.HYPOTHETICAL) continue;
            if (c.tense() == MemoryExtractor.Tense.PAST || c.deleteSignal() || c.sensitiveCategory()) continue;
            if (asked.contains(c.key())) continue;

            MemoryKey def = allKeys.get(c.key());
            String label = def != null ? def.label() : MemoryExtractor.humanizeKey(c.key());
            MemoryItem existing = clearByKey.get(c.key());

            if (existing != null && !c.changeSignal()
                    && ("FORM".equalsIgnoreCase(existing.source()) || "MANUAL".equalsIgnoreCase(existing.source()))) {
                if ("FINANCE".equalsIgnoreCase(c.type())) {
                    String defPeriod = def != null ? def.defaultPeriod() : "NONE";
                    if (FinanceExtractor.withinTolerancePercent(c.value().toFactValue(), existing.value().toFactValue(), defPeriod, 0.05)) {
                        continue;
                    }
                } else if (MemoryService.reconcileValues(existing, c.value(), c.text()) == FinanceExtractor.ReconcileOutcome.SKIP) {
                    continue;
                }
            }

            boolean tooExtreme = isFinance && "FINANCE".equalsIgnoreCase(c.type())
                    && FinanceExtractor.failsTenXSanityCheck(c.value().toFactValue(), activeFinance, c.key(), finMap);
            boolean realConflict = existing != null
                    && !c.changeSignal()
                    && MemoryService.reconcileValues(existing, c.value(), c.text()) == FinanceExtractor.ReconcileOutcome.UPDATE;
            boolean isVague = c.clarity() == MemoryExtractor.Clarity.VAGUE || c.subject() == MemoryExtractor.Subject.UNCLEAR;

            if (!tooExtreme && !realConflict && !(isVague && isQuestion)) continue;

            markClarificationAsked(conversationId, c.key());
            String newVal = "FINANCE".equalsIgnoreCase(c.type())
                    ? FinanceParser.formatValue(c.value().toFactValue())
                    : (c.value().text() != null && !c.value().text().isBlank() ? c.value().text() : c.text());
            if (tooExtreme) {
                return Optional.of(new Clarification(c.key(),
                        newVal + " looks unusually large compared with your saved record — did you mean to save " + newVal + " for your " + label + "?"));
            }
            if (realConflict) {
                String oldVal = "FINANCE".equalsIgnoreCase(existing.type())
                        ? FinanceParser.formatValue(existing.value().toFactValue())
                        : existing.text();
                return Optional.of(new Clarification(c.key(),
                        "Did you mean to update your " + label + " from " + oldVal + " to " + newVal + ", or keep " + oldVal + "?"));
            }
            return Optional.of(new Clarification(c.key(),
                    "Just to be sure, should I save your " + label + " as " + newVal + "?"));
        }
        return Optional.empty();
    }

    private List<String> loadAskedClarifications(long conversationId) {
        return jdbc.sql("SELECT asked_clarifications FROM ask_conversations WHERE id = ?")
                .param(conversationId)
                .query((rs, i) -> {
                    Array arr = rs.getArray(1);
                    return arr == null ? List.<String>of() : Arrays.asList((String[]) arr.getArray());
                }).optional().orElse(List.of());
    }

    private void markClarificationAsked(long conversationId, String key) {
        jdbc.sql("UPDATE ask_conversations SET asked_clarifications = array_append(asked_clarifications, ?) WHERE id = ? AND NOT (? = ANY(asked_clarifications))")
                .param(key).param(conversationId).param(key).update();
    }

    /** Calls the cheapest enabled LIVE model with strict general-memory JSON Schema and records MEMORY_EXTRACTION usage. */
    MemoryExtractor.ExtractionPlan extractViaCheapestModel(long userId, String userText,
                                                         List<MemoryKey> memKeys, List<FinanceField> finFields) {
        Optional<ModelInfo> chosen = cheapestEnabledModel();
        if (chosen.isEmpty()) {
            return MemoryExtractor.extractDeterministic(userText, memKeys, finFields);
        }
        ModelInfo model = chosen.get();
        String safeUserText = MemorySafetyFilter.maskSensitiveIds(userText);

        StringBuilder sys = new StringBuilder();
        sys.append("Extract durable facts ABOUT THE USER from their message. Return JSON matching the schema.\n")
                .append("Only extract facts explicitly stated by the user. Never invent values.\n")
                .append("Allowed types: PROFILE, PREFERENCE, WORK, EDUCATION, PERSONAL, GOAL, HEALTH, FINANCE, OTHER.\n")
                .append("Prefer these catalogue keys: ");
        List<String> keys = new ArrayList<>();
        memKeys.forEach(k -> keys.add(k.key()));
        finFields.forEach(f -> keys.add(f.key()));
        sys.append(String.join(", ", keys)).append(".\n")
                .append("For anything outside those keys, use custom.<snake_case_name>.\n")
                .append("Ignore ephemeral moods/one-off chit-chat. Mark third-party statements as subject=OTHER and hypotheticals/jokes as HYPOTHETICAL.\n")
                .append("Mark hedged/uncertain items clarity=VAGUE. Flag HEALTH or religion/politics/sexuality/caste as sensitive_category=true.\n")
                .append("If user says 'forget that' / 'don't remember this', set forget_last_turn=true. If there are no memories, return {\"forget_last_turn\":false,\"memories\":[]}.");

        ProviderRequest req = new ProviderRequest(
                model.providerCode(), model.modelIdentifier(), sys.toString(),
                List.of(ChatMessage.user(safeUserText)), "JSON", buildExtractionSchema(), 500,
                model.supportsNativeJsonSchema(), model.supportsJsonMode(), 1, null);
        try {
            ProviderResult res = gateway.call(req, false, Duration.ofSeconds(15));
            try {
                usage.recordOther(userId, model.id(), "MEMORY_EXTRACTION", res.usage());
            } catch (RuntimeException ex) {
                log.warn("Failed to record MEMORY_EXTRACTION usage for user {}: {}", userId, ex.toString());
            }
            return parseExtractionResponse(res.text(), memKeys, finFields);
        } catch (RuntimeException e) {
            log.warn("LIVE memory extraction failed on {}, falling back to deterministic rules: {}", model.modelIdentifier(), e.getMessage());
            return MemoryExtractor.extractDeterministic(userText, memKeys, finFields);
        }
    }

    public Optional<ModelInfo> cheapestEnabledModel() {
        return models.list(true).stream()
                .min(Comparator.comparing(m -> {
                    Pricing p = m.activePricing();
                    if (p == null) return new BigDecimal("999999");
                    return p.inputPricePerMtok().add(p.outputPricePerMtok());
                }));
    }

    private static MemoryExtractor.ExtractionPlan parseExtractionResponse(String jsonText,
                                                                          List<MemoryKey> memKeys,
                                                                          List<FinanceField> finFields) {
        if (jsonText == null || jsonText.isBlank()) {
            return new MemoryExtractor.ExtractionPlan(false, List.of(), List.of());
        }
        Map<String, FinanceField> fmap = new LinkedHashMap<>();
        for (FinanceField f : finFields) fmap.put(f.key(), f);
        try {
            JsonNode root = Jsons.read(jsonText);
            boolean forgetLast = root.path("forget_last_turn").asBoolean(false);
            JsonNode arr = root.path("memories");
            if (!arr.isArray()) return new MemoryExtractor.ExtractionPlan(forgetLast, List.of(), List.of());
            List<MemoryExtractor.Candidate> out = new ArrayList<>();
            for (JsonNode n : arr) {
                String type = n.path("type").asText("OTHER").trim().toUpperCase(Locale.ROOT);
                String key = n.path("key").asText("").trim().toLowerCase(Locale.ROOT);
                String text = n.path("text").asText("").trim();
                if (key.isEmpty() && text.isEmpty()) continue;
                String period = n.path("period").asText(fmap.containsKey(key) ? fmap.get(key).defaultPeriod() : "NONE");
                MemoryExtractor.Subject subject = parseEnum(MemoryExtractor.Subject.class, n.path("subject").asText("SELF"), MemoryExtractor.Subject.SELF);
                MemoryExtractor.Tense tense = parseEnum(MemoryExtractor.Tense.class, n.path("tense").asText("CURRENT"), MemoryExtractor.Tense.CURRENT);
                MemoryExtractor.Clarity clarity = parseEnum(MemoryExtractor.Clarity.class, n.path("clarity").asText("CLEAR"), MemoryExtractor.Clarity.CLEAR);
                boolean rough = n.path("rough").asBoolean(false);
                boolean changeSignal = n.path("change_signal").asBoolean(false);
                boolean sens = n.path("sensitive_category").asBoolean(false) || MemorySafetyFilter.isSensitiveCategory(type, key, text);
                boolean del = n.path("delete_signal").asBoolean(false);
                boolean expRem = n.path("explicit_remember").asBoolean(false);
                double conf = n.path("confidence").asDouble(0.85);
                String quote = MemoryExtractor.clipQuote(n.path("quote").asText(text));
                if (subject == MemoryExtractor.Subject.UNCLEAR || rough) clarity = MemoryExtractor.Clarity.VAGUE;
                MemoryValue mv = "FINANCE".equals(type)
                        ? MemoryValue.fromFactValue(FinanceParser.parse(n.path("raw_value").asText(text), period))
                        : new MemoryValue(null, null, "NONE", n.path("raw_value").asText(text));
                out.add(new MemoryExtractor.Candidate(
                        type, key, text, mv, conf, quote, subject, tense, clarity, rough, changeSignal, sens, del, expRem));
            }
            return new MemoryExtractor.ExtractionPlan(forgetLast, List.of(), out);
        } catch (RuntimeException e) {
            return new MemoryExtractor.ExtractionPlan(false, List.of(), List.of());
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> cls, String raw, E fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Enum.valueOf(cls, raw.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return fallback; }
    }

    private static JsonNode buildExtractionSchema() {
        ObjectNode root = Jsons.MAPPER.createObjectNode();
        root.put("type", "object");
        root.put("additionalProperties", false);
        ObjectNode props = root.putObject("properties");
        props.putObject("forget_last_turn").put("type", "boolean");

        ObjectNode item = Jsons.MAPPER.createObjectNode();
        item.put("type", "object");
        item.put("additionalProperties", false);
        ObjectNode ip = item.putObject("properties");
        ArrayNode types = ip.putObject("type").put("type", "string").putArray("enum");
        for (MemoryModels.MemoryType mt : MemoryModels.MemoryType.values()) types.add(mt.name());
        ip.putObject("key").put("type", "string");
        ip.putObject("text").put("type", "string");
        ip.putObject("raw_value").put("type", "string");
        ip.putObject("period").put("type", "string").putArray("enum").add("MONTHLY").add("ANNUAL").add("NONE");
        ip.putObject("subject").put("type", "string").putArray("enum").add("SELF").add("OTHER").add("HYPOTHETICAL").add("UNCLEAR");
        ip.putObject("tense").put("type", "string").putArray("enum").add("CURRENT").add("PAST");
        ip.putObject("clarity").put("type", "string").putArray("enum").add("CLEAR").add("VAGUE");
        ip.putObject("rough").put("type", "boolean");
        ip.putObject("change_signal").put("type", "boolean");
        ip.putObject("sensitive_category").put("type", "boolean");
        ip.putObject("delete_signal").put("type", "boolean");
        ip.putObject("explicit_remember").put("type", "boolean");
        ip.putObject("confidence").put("type", "number").put("minimum", 0).put("maximum", 1);
        ip.putObject("quote").put("type", "string");
        item.putArray("required").add("type").add("key").add("text").add("subject").add("clarity").add("confidence");

        props.putObject("memories").put("type", "array").set("items", item);
        root.putArray("required").add("forget_last_turn").add("memories");
        return root;
    }

    private void saveEventsOnTurnMessages(long userMessageId, List<Long> assistantMessageIds, List<MemoryEvent> events) {
        var jsonb = Jsons.jsonb(events);
        jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?")
                .param(jsonb).param(userMessageId).update();
        if (assistantMessageIds != null) {
            for (Long aid : assistantMessageIds) {
                if (aid != null) {
                    jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?")
                            .param(jsonb).param(aid).update();
                }
            }
        }
    }
}
