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

        if (candidates.isEmpty()) return List.of();

        Map<String, FinanceField> fmap = new LinkedHashMap<>();
        for (FinanceField f : catalogue) fmap.put(f.key(), f);

        List<MemoryEvent> events = new ArrayList<>();
        for (FinanceExtractor.Candidate c : candidates) {
            try {
                if (FinanceSafetyFilter.containsSecret(c.quote()) || FinanceSafetyFilter.containsSecret(c.rawValue())) {
                    events.add(new MemoryEvent("SAFETY_SKIP", null, null, null, "Safety notice",
                            "For your safety I didn't save that", 1.0, null, null));
                    continue;
                }
                FinanceField def = fmap.get(c.fieldKey());
                String label = def != null ? def.label() : FinanceProfileService.humanizeCustomKey(c.fieldKey());
                String formatted = FinanceParser.formatValue(c.value());

                if (c.confidence() >= 0.8) {
                    var outcome = profile.upsertFact(userId, workspaceId, c.fieldKey(), c.value(),
                            "CHAT", userMessageId, c.quote(), c.confidence());
                    if (outcome.outcome() == FinanceExtractor.ReconcileOutcome.SKIP) {
                        continue; // already active with identical normalised value
                    }
                    FinanceFact saved = outcome.fact();
                    events.add(new MemoryEvent(
                            "SAVED", saved.id(), outcome.previousFactId(), saved.fieldKey(), saved.label(),
                            "Saved: " + saved.label() + " " + FinanceParser.formatValue(saved.value()),
                            c.confidence(), c.rawValue(), c.value().period()));
                } else {
                    events.add(new MemoryEvent(
                            "SUGGESTED", null, null, c.fieldKey(), label,
                            "Save " + label + " " + formatted + "?",
                            c.confidence(), c.rawValue(), c.value().period()));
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
                FinanceModels.FactValue fv = FinanceParser.parse(rawVal, period);
                out.add(new FinanceExtractor.Candidate(fk, rawVal, fv, conf, quote));
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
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
        ObjectNode conf = itemProps.putObject("confidence");
        conf.put("type", "number").put("minimum", 0).put("maximum", 1);
        itemProps.putObject("quote").put("type", "string");
        ArrayNode reqItem = item.putArray("required");
        reqItem.add("field_key").add("raw_value").add("period").add("confidence");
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
