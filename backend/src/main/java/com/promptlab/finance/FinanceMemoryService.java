package com.promptlab.finance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.finance.FinanceModels.FinanceFact;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.finance.FinanceModels.MemoryEvent;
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
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Extracts user-shared finance details asynchronously after an Ask reply finishes streaming:
 * - Honours consent (remember_facts)
 * - Runs safety filter first (rejecting passwords/OTPs/CVVs/card numbers; masking PAN/Aadhaar)
 * - DEMO mode uses deterministic regex + synonym matching (zero provider calls)
 * - LIVE mode calls the cheapest enabled model with structured JSON output and records usage under MEMORY_EXTRACTION
 */
@Service
public class FinanceMemoryService {
    private static final Logger log = LoggerFactory.getLogger(FinanceMemoryService.class);

    private final JdbcClient jdbc;
    private final FinanceProfileService profile;
    private final ModelRegistryService models;
    private final ProviderGateway gateway;
    private final UsageService usage;
    private final Set<Long> pendingMessageIds = ConcurrentHashMap.newKeySet();

    public FinanceMemoryService(JdbcClient jdbc, FinanceProfileService profile, ModelRegistryService models,
                                ProviderGateway gateway, UsageService usage) {
        this.jdbc = jdbc;
        this.profile = profile;
        this.models = models;
        this.gateway = gateway;
        this.usage = usage;
    }

    public void markPending(long assistantMessageId) {
        pendingMessageIds.add(assistantMessageId);
    }

    public boolean isPending(long assistantMessageId) {
        return pendingMessageIds.contains(assistantMessageId);
    }

    @Async
    public CompletableFuture<List<MemoryEvent>> extractAsync(long userId, long workspaceId, long userMessageId,
                                                             long assistantMessageId, String userText,
                                                             boolean demoMode) {
        try {
            return CompletableFuture.completedFuture(
                    extractSync(userId, workspaceId, userMessageId, assistantMessageId, userText, demoMode));
        } finally {
            pendingMessageIds.remove(assistantMessageId);
        }
    }

    public List<MemoryEvent> extractSync(long userId, long workspaceId, long userMessageId,
                                         long assistantMessageId, String userText, boolean demoMode) {
        if (userText == null || userText.isBlank()) return List.of();
        if (!profile.getConsent(userId).rememberFacts()) {
            return List.of();
        }
        if (FinanceSafetyFilter.containsSecret(userText)) {
            List<MemoryEvent> warn = List.of(new MemoryEvent(
                    "SAFETY_SKIP", null, null, null, "Safety notice",
                    "For your safety I didn't save that", 1.0, null, null));
            saveEventsOnMessage(assistantMessageId, warn);
            return warn;
        }

        List<FinanceField> catalogue = profile.listFields();
        if (!FinanceExtractor.shouldRunExtractor(userText, catalogue)) {
            return List.of();
        }

        List<FinanceExtractor.Candidate> candidates = demoMode
                ? FinanceExtractor.extractDeterministic(userText, catalogue)
                : extractViaCheapestModel(userId, userText, catalogue);

        List<FinanceFact> activeFacts = profile.listActiveFacts(userId);
        Map<String, FinanceField> fmap = new LinkedHashMap<>();
        for (FinanceField f : catalogue) fmap.put(f.key(), f);

        if (candidates.isEmpty()) {
            return List.of();
        }

        Map<String, FinanceFact> clearByKey = new LinkedHashMap<>();
        for (FinanceFact f : activeFacts) {
            if ("CLEAR".equalsIgnoreCase(f.clarity())) {
                clearByKey.put(f.fieldKey(), f);
            }
        }

        List<MemoryEvent> events = new ArrayList<>();
        for (FinanceExtractor.Candidate c : candidates) {
            try {
                if (FinanceSafetyFilter.containsSecret(c.quote()) || FinanceSafetyFilter.containsSecret(c.rawValue())) {
                    events.add(new MemoryEvent("SAFETY_SKIP", null, null, null, "Safety notice",
                            "For your safety I didn't save that", 1.0, null, null, "CLEAR"));
                    continue;
                }
                if (c.subject() == FinanceExtractor.Subject.OTHER || c.subject() == FinanceExtractor.Subject.HYPOTHETICAL) {
                    continue; // Never store third-party, jokes, wishes, or hypotheticals
                }
                FinanceField def = fmap.get(c.fieldKey());
                String label = def != null ? def.label() : FinanceProfileService.humanizeCustomKey(c.fieldKey());
                String defPeriod = def != null ? def.defaultPeriod() : "NONE";

                if (c.tense() == FinanceExtractor.Tense.PAST) {
                    profile.recordPastHistoryFact(userId, workspaceId, c.fieldKey(), c.value(),
                            userMessageId, c.quote(), c.confidence());
                    continue; // Never overwrite current ACTIVE value with past history
                }

                FinanceFact existingClear = clearByKey.get(c.fieldKey());
                // Trust order FORM > MANUAL > CHAT: within ±5% of FORM/MANUAL (no change word) -> keep existing, no change
                if (existingClear != null && !c.hasChangeWord()
                        && ("FORM".equalsIgnoreCase(existingClear.source()) || "MANUAL".equalsIgnoreCase(existingClear.source()))
                        && FinanceExtractor.withinTolerancePercent(c.value(), existingClear.value(), defPeriod, 0.05)) {
                    continue;
                }

                boolean tooExtreme = FinanceExtractor.failsTenXSanityCheck(c.value(), activeFacts, c.fieldKey(), fmap);
                boolean realConflict = existingClear != null
                        && !c.hasChangeWord()
                        && FinanceExtractor.reconcile(existingClear, c.value()) == FinanceExtractor.ReconcileOutcome.UPDATE;

                String effectiveClarity;
                if (tooExtreme || realConflict || c.subject() == FinanceExtractor.Subject.UNCLEAR
                        || c.clarity() == FinanceExtractor.Clarity.VAGUE) {
                    effectiveClarity = "VAGUE";
                } else {
                    effectiveClarity = "CLEAR";
                }

                if ("VAGUE".equals(effectiveClarity)) {
                    var outcome = profile.upsertFact(userId, workspaceId, c.fieldKey(), c.value(),
                            "CHAT", userMessageId, c.quote(), Math.min(c.confidence(), 0.75), "VAGUE");
                    if (outcome.outcome() == FinanceExtractor.ReconcileOutcome.SKIP) continue;
                    FinanceFact saved = outcome.fact();
                    String chipMsg = tooExtreme
                            ? "Needs confirmation (unusually large): " + saved.label() + " " + FinanceParser.formatValue(saved.value())
                            : "Needs confirmation: " + saved.label() + " ~" + FinanceParser.formatValue(saved.value());
                    events.add(new MemoryEvent(
                            "VAGUE", saved.id(), outcome.previousFactId(), saved.fieldKey(), saved.label(),
                            chipMsg, c.confidence(), c.rawValue(), c.value().period(), "VAGUE"));
                } else if (c.confidence() >= 0.8) {
                    var outcome = profile.upsertFact(userId, workspaceId, c.fieldKey(), c.value(),
                            "CHAT", userMessageId, c.quote(), c.confidence(), "CLEAR");
                    if (outcome.outcome() == FinanceExtractor.ReconcileOutcome.SKIP) continue;
                    FinanceFact saved = outcome.fact();
                    events.add(new MemoryEvent(
                            "SAVED", saved.id(), outcome.previousFactId(), saved.fieldKey(), saved.label(),
                            "Saved: " + saved.label() + " " + FinanceParser.formatValue(saved.value()),
                            c.confidence(), c.rawValue(), c.value().period(), "CLEAR"));
                } else {
                    events.add(new MemoryEvent(
                            "SUGGESTED", null, null, c.fieldKey(), label,
                            "Save " + label + " " + FinanceParser.formatValue(c.value()) + "?",
                            c.confidence(), c.rawValue(), c.value().period(), "CLEAR"));
                }
            } catch (RuntimeException e) {
                log.debug("Skipping candidate {} for user {}: {}", c.fieldKey(), userId, e.getMessage());
            }
        }
        if (!events.isEmpty()) {
            saveEventsOnMessage(assistantMessageId, events);
        }
        return events;
    }

    /**
     * Checks whether the current user turn introduces a conflict (>5% without change cue), 10x sanity outlier, or
     * vague detail that matters to this turn and has not yet been clarified in this conversation.
     * Records at most ONE field key per conversation so we never ask twice about the same thing.
     */
    public String prepareClarificationQuestion(long userId, long conversationId, String userText) {
        if (userText == null || userText.isBlank()) return null;
        if (!profile.getConsent(userId).rememberFacts()) return null;
        if (FinanceSafetyFilter.containsSecret(userText)) return null;

        List<FinanceField> catalogue = profile.listFields();
        if (!FinanceExtractor.shouldRunExtractor(userText, catalogue)) return null;
        List<FinanceExtractor.Candidate> candidates = FinanceExtractor.extractDeterministic(userText, catalogue);
        if (candidates.isEmpty()) return null;

        Set<String> alreadyAsked = new HashSet<>(loadAskedClarifications(conversationId));
        List<FinanceFact> activeFacts = profile.listActiveFacts(userId);
        Map<String, FinanceFact> clearByKey = new LinkedHashMap<>();
        for (FinanceFact f : activeFacts) {
            if ("CLEAR".equalsIgnoreCase(f.clarity())) clearByKey.put(f.fieldKey(), f);
        }
        Map<String, FinanceField> fmap = new LinkedHashMap<>();
        for (FinanceField f : catalogue) fmap.put(f.key(), f);

        String lower = userText.toLowerCase(Locale.ROOT);
        boolean mattersToQuestion = lower.contains("?")
                || lower.matches(".*\\b(salary|pay|income|bonus|tax|pf|tds|rent|emi|worth|total|earn|changed|is)\\b.*");

        for (FinanceExtractor.Candidate c : candidates) {
            if (c.subject() == FinanceExtractor.Subject.OTHER || c.subject() == FinanceExtractor.Subject.HYPOTHETICAL) {
                continue;
            }
            if (c.tense() == FinanceExtractor.Tense.PAST) continue;
            if (alreadyAsked.contains(c.fieldKey())) continue;

            FinanceField def = fmap.get(c.fieldKey());
            String label = def != null ? def.label() : FinanceProfileService.humanizeCustomKey(c.fieldKey());
            String defPeriod = def != null ? def.defaultPeriod() : "NONE";
            FinanceFact existingClear = clearByKey.get(c.fieldKey());

            if (existingClear != null && !c.hasChangeWord()
                    && ("FORM".equalsIgnoreCase(existingClear.source()) || "MANUAL".equalsIgnoreCase(existingClear.source()))
                    && FinanceExtractor.withinTolerancePercent(c.value(), existingClear.value(), defPeriod, 0.05)) {
                continue; // within ±5% of form value -> no change, no question
            }

            boolean tooExtreme = FinanceExtractor.failsTenXSanityCheck(c.value(), activeFacts, c.fieldKey(), fmap);
            boolean realConflict = existingClear != null
                    && !c.hasChangeWord()
                    && FinanceExtractor.reconcile(existingClear, c.value()) == FinanceExtractor.ReconcileOutcome.UPDATE;
            boolean isVague = c.clarity() == FinanceExtractor.Clarity.VAGUE || c.subject() == FinanceExtractor.Subject.UNCLEAR;

            if (!tooExtreme && !realConflict && !(isVague && mattersToQuestion)) {
                continue;
            }
            if (!tooExtreme && !realConflict && !lower.contains("?")) {
                // Plain statement like "bonus maybe 50k" without a question -> just store VAGUE cleanly
                continue;
            }

            markClarificationAsked(conversationId, c.fieldKey());
            String newVal = FinanceParser.formatValue(c.value());
            if (tooExtreme) {
                return newVal + " looks unusually large compared with your saved payslip — did you mean to save "
                        + newVal + " for your " + label + "?";
            }
            if (realConflict) {
                String oldVal = FinanceParser.formatValue(existingClear.value());
                return "Did you mean to update your " + label + " from " + oldVal + " to " + newVal
                        + ", or keep " + oldVal + "?";
            }
            return "Just to be sure, is your " + label + " confirmed at " + newVal + "?";
        }
        return null;
    }

    private List<String> loadAskedClarifications(long conversationId) {
        return jdbc.sql("SELECT asked_clarifications FROM ask_conversations WHERE id = ?")
                .param(conversationId)
                .query((rs, i) -> {
                    java.sql.Array arr = rs.getArray(1);
                    return arr == null ? List.<String>of() : Arrays.asList((String[]) arr.getArray());
                }).optional().orElse(List.of());
    }

    private void markClarificationAsked(long conversationId, String fieldKey) {
        jdbc.sql("UPDATE ask_conversations SET asked_clarifications = array_append(asked_clarifications, ?) WHERE id = ? AND NOT (? = ANY(asked_clarifications))")
                .param(fieldKey).param(conversationId).param(fieldKey).update();
    }

    /** Calls the cheapest enabled LIVE model with strict JSON Schema extraction and records MEMORY_EXTRACTION usage. */
    List<FinanceExtractor.Candidate> extractViaCheapestModel(long userId, String userText, List<FinanceField> catalogue) {
        Optional<ModelInfo> chosen = cheapestEnabledModel();
        if (chosen.isEmpty()) {
            return FinanceExtractor.extractDeterministic(userText, catalogue);
        }
        ModelInfo model = chosen.get();
        String safeUserText = FinanceSafetyFilter.maskSensitiveIds(userText);

        StringBuilder sys = new StringBuilder();
        sys.append("Extract structured personal finance facts from the user's message. Return JSON matching the schema.\n")
                .append("Only extract facts explicitly stated by the user. Never invent values.\n")
                .append("Available catalogue field_key values: ");
        List<String> keys = catalogue.stream().map(FinanceField::key).toList();
        sys.append(String.join(", ", keys)).append(".\n")
                .append("If a finance detail is outside that list (e.g. dependents, planned purchase, goal), use custom.<snake_case_name>.\n")
                .append("If there are no extractable finance facts, return {\"facts\":[]}.");

        JsonNode schema = buildExtractionSchema();
        ProviderRequest req = new ProviderRequest(
                model.providerCode(), model.modelIdentifier(), sys.toString(),
                List.of(ChatMessage.user(safeUserText)), "JSON", schema, 400,
                model.supportsNativeJsonSchema(), model.supportsJsonMode(), 1, null);
        try {
            ProviderResult res = gateway.call(req, false, Duration.ofSeconds(15));
            try {
                usage.recordOther(userId, model.id(), "MEMORY_EXTRACTION", res.usage());
            } catch (RuntimeException ex) {
                log.warn("Failed to record MEMORY_EXTRACTION usage for user {}: {}", userId, ex.toString());
            }
            return parseExtractionResponse(res.text(), catalogue);
        } catch (RuntimeException e) {
            log.warn("LIVE memory extraction failed on {}, falling back to local rules: {}", model.modelIdentifier(), e.getMessage());
            return FinanceExtractor.extractDeterministic(userText, catalogue);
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

    private static List<FinanceExtractor.Candidate> parseExtractionResponse(String jsonText, List<FinanceField> catalogue) {
        if (jsonText == null || jsonText.isBlank()) return List.of();
        Map<String, FinanceField> fmap = new LinkedHashMap<>();
        for (FinanceField f : catalogue) fmap.put(f.key(), f);
        try {
            JsonNode root = Jsons.read(jsonText);
            JsonNode arr = root.path("facts");
            if (!arr.isArray()) return List.of();
            List<FinanceExtractor.Candidate> out = new ArrayList<>();
            for (JsonNode n : arr) {
                String fk = n.path("field_key").asText("").trim().toLowerCase(Locale.ROOT);
                String rawVal = n.path("raw_value").asText("").trim();
                if (fk.isEmpty() || rawVal.isEmpty()) continue;
                if (!fmap.containsKey(fk) && !fk.startsWith("custom.")) continue;
                FinanceField def = fmap.get(fk);
                String period = n.path("period").asText(def != null ? def.defaultPeriod() : "NONE");
                double conf = n.path("confidence").asDouble(0.85);
                String quote = n.path("quote").asText(rawVal);
                FinanceExtractor.Subject subject = parseEnum(FinanceExtractor.Subject.class, n.path("subject").asText("SELF"), FinanceExtractor.Subject.SELF);
                FinanceExtractor.Tense tense = parseEnum(FinanceExtractor.Tense.class, n.path("tense").asText("CURRENT"), FinanceExtractor.Tense.CURRENT);
                FinanceExtractor.Clarity clarity = parseEnum(FinanceExtractor.Clarity.class, n.path("clarity").asText("CLEAR"), FinanceExtractor.Clarity.CLEAR);
                boolean hasChange = n.path("has_change_word").asBoolean(false);
                if (subject == FinanceExtractor.Subject.UNCLEAR) clarity = FinanceExtractor.Clarity.VAGUE;
                FinanceModels.FactValue fv = FinanceParser.parse(rawVal, period);
                out.add(new FinanceExtractor.Candidate(fk, rawVal, fv, conf, quote, subject, tense, clarity, hasChange));
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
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
        ObjectNode item = Jsons.MAPPER.createObjectNode();
        item.put("type", "object");
        item.put("additionalProperties", false);
        ObjectNode itemProps = item.putObject("properties");
        itemProps.putObject("field_key").put("type", "string");
        itemProps.putObject("raw_value").put("type", "string");
        ArrayNode periods = itemProps.putObject("period").put("type", "string").putArray("enum");
        periods.add("MONTHLY").add("ANNUAL").add("NONE");
        ArrayNode subjects = itemProps.putObject("subject").put("type", "string").putArray("enum");
        subjects.add("SELF").add("OTHER").add("HYPOTHETICAL").add("UNCLEAR");
        ArrayNode tenses = itemProps.putObject("tense").put("type", "string").putArray("enum");
        tenses.add("CURRENT").add("PAST");
        ArrayNode clarities = itemProps.putObject("clarity").put("type", "string").putArray("enum");
        clarities.add("CLEAR").add("VAGUE");
        itemProps.putObject("has_change_word").put("type", "boolean");
        ObjectNode conf = itemProps.putObject("confidence");
        conf.put("type", "number").put("minimum", 0).put("maximum", 1);
        itemProps.putObject("quote").put("type", "string");
        ArrayNode reqItem = item.putArray("required");
        reqItem.add("field_key").add("raw_value").add("period").add("subject").add("tense").add("clarity").add("confidence");
        ObjectNode factsProp = root.putObject("properties").putObject("facts");
        factsProp.put("type", "array").set("items", item);
        root.putArray("required").add("facts");
        return root;
    }

    private void saveEventsOnMessage(long assistantMessageId, List<MemoryEvent> events) {
        jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?")
                .param(Jsons.jsonb(events)).param(assistantMessageId).update();
    }
}
