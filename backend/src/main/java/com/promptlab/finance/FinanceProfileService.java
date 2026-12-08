package com.promptlab.finance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.finance.FinanceModels.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Array;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Manages the finance field catalogue, user-scoped bitemporal facts (ACTIVE/SUPERSEDED/DELETED), consent settings,
 * Undo/Confirm operations, full user data wipe ("Delete all"), and aggregate-only admin counts.
 */
@Service
public class FinanceProfileService {
    private static final TypeReference<List<MemoryEvent>> MEMORY_EVENTS_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public FinanceProfileService(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    // ------------------------------------------------------------------ Field catalogue

    public List<FinanceField> listFields() {
        return jdbc.sql("""
                SELECT key, label, field_group, default_period, synonyms
                FROM finance_fields
                ORDER BY sort_order, key""")
                .query((rs, i) -> {
                    Array arr = rs.getArray("synonyms");
                    List<String> syns = arr == null ? List.of() : Arrays.asList((String[]) arr.getArray());
                    return new FinanceField(
                            rs.getString("key"),
                            rs.getString("label"),
                            rs.getString("field_group"),
                            rs.getString("default_period"),
                            syns);
                }).list();
    }

    public Map<String, FinanceField> fieldMap() {
        Map<String, FinanceField> map = new LinkedHashMap<>();
        for (FinanceField f : listFields()) map.put(f.key(), f);
        return map;
    }

    @PreAuthorize("hasRole('ADMIN')")
    public FinanceField upsertField(FinanceField req) {
        String key = normalizeFieldKey(req.key());
        if (key.startsWith("custom.")) {
            throw ApiException.badRequest("Catalogue keys cannot start with custom.");
        }
        String label = req.label() == null ? "" : req.label().trim();
        if (label.isEmpty() || label.length() > 120) {
            throw ApiException.badRequest("Field label is required (max 120 chars)");
        }
        String grp = req.group() == null ? "OTHER" : req.group().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("INCOME", "DEDUCTION", "TAX", "LOAN", "OTHER").contains(grp)) {
            throw ApiException.badRequest("group must be INCOME, DEDUCTION, TAX, LOAN, or OTHER");
        }
        String defPeriod = req.defaultPeriod() == null ? "NONE" : req.defaultPeriod().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MONTHLY", "ANNUAL", "NONE").contains(defPeriod)) {
            throw ApiException.badRequest("defaultPeriod must be MONTHLY, ANNUAL, or NONE");
        }
        List<String> syns = req.synonyms() == null ? List.of()
                : req.synonyms().stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        jdbc.sql("""
                INSERT INTO finance_fields (key, label, field_group, default_period, synonyms, sort_order)
                VALUES (?, ?, ?, ?, ARRAY(SELECT jsonb_array_elements_text(?::jsonb)), 999)
                ON CONFLICT (key) DO UPDATE SET
                    label = EXCLUDED.label,
                    field_group = EXCLUDED.field_group,
                    default_period = EXCLUDED.default_period,
                    synonyms = EXCLUDED.synonyms""")
                .param(key).param(label).param(grp).param(defPeriod).param(Jsons.jsonb(syns))
                .update();
        return fieldMap().get(key);
    }

    // ------------------------------------------------------------------ Consent

    public record ConsentView(boolean rememberFacts, OffsetDateTime updatedAt) {}

    public ConsentView getConsent(long userId) {
        return jdbc.sql("SELECT remember_facts, updated_at FROM finance_consents WHERE user_id = ?")
                .param(userId)
                .query((rs, i) -> new ConsentView(rs.getBoolean("remember_facts"), rs.getObject("updated_at", OffsetDateTime.class)))
                .optional()
                .orElse(new ConsentView(true, null));
    }

    public ConsentView setConsent(AuthUser u, boolean rememberFacts) {
        OffsetDateTime ts = jdbc.sql("""
                INSERT INTO finance_consents (user_id, remember_facts, updated_at)
                VALUES (?, ?, now())
                ON CONFLICT (user_id) DO UPDATE SET remember_facts = EXCLUDED.remember_facts, updated_at = now()
                RETURNING updated_at""")
                .param(u.id()).param(rememberFacts).query(OffsetDateTime.class).single();
        return new ConsentView(rememberFacts, ts);
    }

    // ------------------------------------------------------------------ Facts CRUD & bitemporal writes

    public List<FinanceFact> listActiveFacts(long userId) {
        return listFacts(userId, false);
    }

    public List<FinanceFact> listFactsWithHistory(long userId) {
        return listFacts(userId, true);
    }

    private List<FinanceFact> listFacts(long userId, boolean includeHistory) {
        Map<String, FinanceField> fmap = fieldMap();
        List<FinanceFact> active = jdbc.sql("""
                SELECT id, user_id, field_key, value::text AS val, source, source_message_id, quote, confidence,
                       clarity, status, supersedes_id, created_at
                FROM finance_facts
                WHERE user_id = ? AND status = 'ACTIVE'
                ORDER BY clarity ASC, id ASC""")
                .param(userId)
                .query((rs, i) -> mapFact(rs.getLong("id"), rs.getLong("user_id"), rs.getString("field_key"),
                        fmap, rs.getString("val"), rs.getString("source"),
                        (Long) rs.getObject("source_message_id"), rs.getString("quote"),
                        rs.getDouble("confidence"), rs.getString("clarity"), rs.getString("status"),
                        (Long) rs.getObject("supersedes_id"), rs.getObject("created_at", OffsetDateTime.class),
                        List.of()))
                .list();

        if (!includeHistory || active.isEmpty()) return active;

        Map<String, List<FactHistoryEntry>> historyByKey = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT id, field_key, value::text AS val, source, created_at, status
                FROM finance_facts
                WHERE user_id = ? AND status IN ('SUPERSEDED', 'DELETED')
                ORDER BY id DESC""")
                .param(userId)
                .query((rs, i) -> {
                    String fk = rs.getString("field_key");
                    FactHistoryEntry entry = new FactHistoryEntry(
                            rs.getLong("id"),
                            parseFactValueJson(rs.getString("val")),
                            rs.getString("source"),
                            rs.getObject("created_at", OffsetDateTime.class),
                            rs.getString("status"));
                    historyByKey.computeIfAbsent(fk, k -> new ArrayList<>()).add(entry);
                    return null;
                }).list();

        return active.stream()
                .map(f -> new FinanceFact(f.id(), f.userId(), f.fieldKey(), f.label(), f.group(), f.value(),
                        f.source(), f.sourceMessageId(), f.quote(), f.confidence(), f.clarity(), f.status(),
                        f.supersedesId(), f.createdAt(), historyByKey.getOrDefault(f.fieldKey(), List.of())))
                .toList();
    }

    public FinanceFact requireOwnedFact(long userId, long factId) {
        return requireOwnedFact(userId, factId, false);
    }

    public FinanceFact requireOwnedFact(long userId, long factId, boolean includeHistory) {
        Map<String, FinanceField> fmap = fieldMap();
        FinanceFact fact = jdbc.sql("""
                SELECT id, user_id, field_key, value::text AS val, source, source_message_id, quote, confidence,
                       clarity, status, supersedes_id, created_at
                FROM finance_facts
                WHERE id = ? AND user_id = ? AND status <> 'DELETED'""")
                .param(factId).param(userId)
                .query((rs, i) -> mapFact(rs.getLong("id"), rs.getLong("user_id"), rs.getString("field_key"),
                        fmap, rs.getString("val"), rs.getString("source"),
                        (Long) rs.getObject("source_message_id"), rs.getString("quote"),
                        rs.getDouble("confidence"), rs.getString("clarity"), rs.getString("status"),
                        (Long) rs.getObject("supersedes_id"), rs.getObject("created_at", OffsetDateTime.class),
                        List.of()))
                .optional()
                // Strict privacy: callers (including admins) receive 404 on someone else's fact
                .orElseThrow(() -> ApiException.notFound("Finance fact"));
        if (!includeHistory) return fact;
        List<FactHistoryEntry> history = jdbc.sql("""
                SELECT id, value::text AS val, source, created_at, status
                FROM finance_facts
                WHERE user_id = ? AND field_key = ? AND status IN ('SUPERSEDED', 'DELETED')
                ORDER BY id DESC""")
                .param(userId).param(fact.fieldKey())
                .query((rs, i) -> new FactHistoryEntry(
                        rs.getLong("id"), parseFactValueJson(rs.getString("val")),
                        rs.getString("source"), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getString("status")))
                .list();
        return new FinanceFact(fact.id(), fact.userId(), fact.fieldKey(), fact.label(), fact.group(), fact.value(),
                fact.source(), fact.sourceMessageId(), fact.quote(), fact.confidence(), fact.clarity(), fact.status(),
                fact.supersedesId(), fact.createdAt(), history);
    }

    public record UpsertOutcome(FinanceExtractor.ReconcileOutcome outcome, FinanceFact fact, Long previousFactId) {}

    public UpsertOutcome upsertFact(long userId, long workspaceId, String rawKey, FactValue candidate,
                                    String source, Long sourceMessageId, String rawQuote, double confidence) {
        return upsertFact(userId, workspaceId, rawKey, candidate, source, sourceMessageId, rawQuote, confidence, "CLEAR");
    }

    public UpsertOutcome upsertFact(long userId, long workspaceId, String rawKey, FactValue candidate,
                                    String source, Long sourceMessageId, String rawQuote, double confidence, String rawClarity) {
        String key = normalizeFieldKey(rawKey);
        String clarity = "VAGUE".equalsIgnoreCase(rawClarity) ? "VAGUE" : "CLEAR";
        Map<String, FinanceField> fmap = fieldMap();
        if (!key.startsWith("custom.") && !fmap.containsKey(key)) {
            throw ApiException.badRequest("Unknown finance field '" + key + "'");
        }
        String src = normalizeSource(source);
        if (FinanceSafetyFilter.containsSecret(rawQuote) || FinanceSafetyFilter.containsSecret(candidate == null ? null : candidate.text())) {
            throw ApiException.badRequest("SAFETY_BLOCK", "For your safety sensitive credentials cannot be saved", List.of());
        }
        FactValue cleanValue = sanitizeFactValue(candidate, fmap.get(key));
        String cleanQuote = rawQuote == null ? null : FinanceSafetyFilter.maskSensitiveIds(rawQuote.replaceAll("\\s+", " ").trim());
        if (cleanQuote != null && cleanQuote.length() > 200) {
            cleanQuote = cleanQuote.substring(0, 197) + "...";
        }
        String finalQuote = cleanQuote;

        return Objects.requireNonNull(tx.execute(status -> {
            FinanceFact existingSameClarity = jdbc.sql("""
                    SELECT id, user_id, field_key, value::text AS val, source, source_message_id, quote, confidence,
                           clarity, status, supersedes_id, created_at
                    FROM finance_facts
                    WHERE user_id = ? AND field_key = ? AND status = 'ACTIVE' AND clarity = ?
                    ORDER BY id DESC LIMIT 1
                    FOR UPDATE""")
                    .param(userId).param(key).param(clarity)
                    .query((rs, i) -> mapFact(rs.getLong("id"), rs.getLong("user_id"), rs.getString("field_key"),
                            fmap, rs.getString("val"), rs.getString("source"),
                            (Long) rs.getObject("source_message_id"), rs.getString("quote"),
                            rs.getDouble("confidence"), rs.getString("clarity"), rs.getString("status"),
                            (Long) rs.getObject("supersedes_id"), rs.getObject("created_at", OffsetDateTime.class),
                            List.of()))
                    .optional().orElse(null);

            FinanceExtractor.ReconcileOutcome rec = FinanceExtractor.reconcile(existingSameClarity, cleanValue);
            if (rec == FinanceExtractor.ReconcileOutcome.SKIP) {
                return new UpsertOutcome(FinanceExtractor.ReconcileOutcome.SKIP, existingSameClarity, null);
            }
            Long prevId = null;
            if (existingSameClarity != null) {
                prevId = existingSameClarity.id();
                jdbc.sql("UPDATE finance_facts SET status = 'SUPERSEDED' WHERE id = ?").param(prevId).update();
            }
            if ("CLEAR".equals(clarity)) {
                // Saving/confirming a CLEAR fact supersedes any pending VAGUE fact for the same key
                jdbc.sql("UPDATE finance_facts SET status = 'SUPERSEDED' WHERE user_id = ? AND field_key = ? AND status = 'ACTIVE' AND clarity = 'VAGUE'")
                        .param(userId).param(key).update();
            }
            long newId = jdbc.sql("""
                    INSERT INTO finance_facts
                        (workspace_id, user_id, field_key, value, source, source_message_id, quote, confidence, clarity, status, supersedes_id)
                    VALUES (?,?,?,?,?,?,?,?,?,'ACTIVE',?) RETURNING id""")
                    .param(workspaceId).param(userId).param(key).param(Jsons.jsonb(cleanValue))
                    .param(src).param(sourceMessageId).param(finalQuote)
                    .param(BigDecimal.valueOf(Math.max(0.0, Math.min(1.0, confidence))))
                    .param(clarity)
                    .param(prevId)
                    .query(Long.class).single();
            FinanceFact saved = requireOwnedFact(userId, newId, true);
            return new UpsertOutcome(rec, saved, prevId);
        }));
    }

    /** Records a past historical value without modifying the user's current ACTIVE fact. */
    public void recordPastHistoryFact(long userId, long workspaceId, String rawKey, FactValue candidate,
                                      Long sourceMessageId, String rawQuote, double confidence) {
        String key = normalizeFieldKey(rawKey);
        Map<String, FinanceField> fmap = fieldMap();
        if (!key.startsWith("custom.") && !fmap.containsKey(key)) return;
        if (FinanceSafetyFilter.containsSecret(rawQuote)) return;
        FactValue cleanValue = sanitizeFactValue(candidate, fmap.get(key));
        String cleanQuote = rawQuote == null ? null : FinanceSafetyFilter.maskSensitiveIds(rawQuote.replaceAll("\\s+", " ").trim());
        if (cleanQuote != null && cleanQuote.length() > 200) cleanQuote = cleanQuote.substring(0, 197) + "...";
        jdbc.sql("""
                INSERT INTO finance_facts
                    (workspace_id, user_id, field_key, value, source, source_message_id, quote, confidence, clarity, status, supersedes_id)
                VALUES (?,?,?,?,'CHAT',?,?,?, 'CLEAR', 'SUPERSEDED', NULL)""")
                .param(workspaceId).param(userId).param(key).param(Jsons.jsonb(cleanValue))
                .param(sourceMessageId).param(cleanQuote)
                .param(BigDecimal.valueOf(Math.max(0.0, Math.min(1.0, confidence))))
                .update();
    }

    /** Promotes a VAGUE / unconfirmed fact to ACTIVE + CLEAR, superseding any earlier conflicting CLEAR fact. */
    public FinanceFact confirmFact(AuthUser u, long factId) {
        return tx.execute(status -> {
            FinanceFact vague = requireOwnedFact(u.id(), factId, true);
            if ("CLEAR".equalsIgnoreCase(vague.clarity())) {
                return vague;
            }
            Long prevClearId = jdbc.sql("""
                    SELECT id FROM finance_facts
                    WHERE user_id = ? AND field_key = ? AND status = 'ACTIVE' AND clarity = 'CLEAR' AND id <> ?
                    FOR UPDATE""")
                    .param(u.id()).param(vague.fieldKey()).param(factId)
                    .query(Long.class).optional().orElse(null);
            if (prevClearId != null) {
                jdbc.sql("UPDATE finance_facts SET status = 'SUPERSEDED' WHERE id = ?").param(prevClearId).update();
            }
            jdbc.sql("UPDATE finance_facts SET clarity = 'CLEAR', supersedes_id = ? WHERE id = ? AND user_id = ?")
                    .param(prevClearId).param(factId).param(u.id()).update();
            markMessageMemoryEventStatus(u.id(), factId, "SAVED",
                    "Saved: " + vague.label() + " " + FinanceParser.formatValue(vague.value()));
            return requireOwnedFact(u.id(), factId, true);
        });
    }

    public FinanceFact addManualFact(AuthUser u, String fieldKey, String rawValue, String period) {
        String key = normalizeFieldKey(fieldKey);
        Map<String, FinanceField> fmap = fieldMap();
        FinanceField field = fmap.get(key);
        if (field == null && !key.startsWith("custom.")) {
            throw ApiException.badRequest("Unknown finance field '" + key + "' (use a catalogue key or custom.<name>)");
        }
        String defPeriod = period != null && !period.isBlank() ? period : (field != null ? field.defaultPeriod() : "NONE");
        FactValue fv = FinanceParser.parse(rawValue, defPeriod);
        if (fv.amount() == null && (fv.text() == null || fv.text().isBlank())) {
            throw ApiException.badRequest("Value is required");
        }
        return upsertFact(u.id(), u.workspaceId(), key, fv, "MANUAL", null, rawValue, 1.0).fact();
    }

    public FinanceFact editManualFact(AuthUser u, long factId, String rawValue, String period) {
        FinanceFact cur = requireOwnedFact(u.id(), factId);
        FinanceField field = fieldMap().get(cur.fieldKey());
        String defPeriod = period != null && !period.isBlank() ? period
                : (cur.value() != null && cur.value().period() != null ? cur.value().period()
                : (field != null ? field.defaultPeriod() : "NONE"));
        FactValue fv = FinanceParser.parse(rawValue, defPeriod);
        if (fv.amount() == null && (fv.text() == null || fv.text().isBlank())) {
            throw ApiException.badRequest("Value is required");
        }
        return upsertFact(u.id(), u.workspaceId(), cur.fieldKey(), fv, "MANUAL", null, rawValue, 1.0).fact();
    }

    public void deleteFact(AuthUser u, long factId) {
        requireOwnedFact(u.id(), factId);
        jdbc.sql("UPDATE finance_facts SET status = 'DELETED' WHERE id = ? AND user_id = ?")
                .param(factId).param(u.id()).update();
    }

    /** Undoes a saved fact: marks the undone row DELETED and restores its predecessor (supersedes_id) back to ACTIVE. */
    public Optional<FinanceFact> undoFact(AuthUser u, long factId) {
        return tx.execute(status -> {
            record Row(long id, String fieldKey, Long supersedesId) {}
            Row row = jdbc.sql("SELECT id, field_key, supersedes_id FROM finance_facts WHERE id = ? AND user_id = ? FOR UPDATE")
                    .param(factId).param(u.id())
                    .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3)))
                    .optional()
                    .orElseThrow(() -> ApiException.notFound("Finance fact"));

            jdbc.sql("UPDATE finance_facts SET status = 'DELETED' WHERE id = ? AND user_id = ?")
                    .param(factId).param(u.id()).update();

            Optional<FinanceFact> restored = Optional.empty();
            if (row.supersedesId() != null) {
                int updated = jdbc.sql("""
                        UPDATE finance_facts SET status = 'ACTIVE'
                        WHERE id = ? AND user_id = ? AND status = 'SUPERSEDED'""")
                        .param(row.supersedesId()).param(u.id()).update();
                if (updated > 0) {
                    restored = Optional.of(requireOwnedFact(u.id(), row.supersedesId()));
                }
            }
            markMessageMemoryEventStatus(u.id(), factId, "UNDONE", "Undone");
            return restored;
        });
    }

    public FinanceFact confirmSuggestedFact(AuthUser u, long messageId, String fieldKey, String rawValue, String period) {
        var consent = getConsent(u.id());
        if (!consent.rememberFacts()) {
            throw ApiException.badRequest("Enable \"Remember finance details I share\" to save suggested facts");
        }
        String key = normalizeFieldKey(fieldKey);
        FinanceField field = fieldMap().get(key);
        String defPeriod = period != null && !period.isBlank() ? period : (field != null ? field.defaultPeriod() : "NONE");
        FactValue fv = FinanceParser.parse(rawValue, defPeriod);
        UpsertOutcome out = upsertFact(u.id(), u.workspaceId(), key, fv, "CHAT", messageId, rawValue, 0.90);
        updateMessageSuggestion(u.id(), messageId, key, "SAVED", out.fact().id(), out.previousFactId(),
                "Saved: " + out.fact().label() + " " + FinanceParser.formatValue(out.fact().value()));
        return out.fact();
    }

    public void dismissSuggestedFact(AuthUser u, long messageId, String fieldKey) {
        updateMessageSuggestion(u.id(), messageId, normalizeFieldKey(fieldKey), "DISMISSED", null, null, null);
    }

    public void deleteAllUserData(AuthUser u) {
        tx.executeWithoutResult(status -> {
            jdbc.sql("DELETE FROM finance_facts WHERE user_id = ?").param(u.id()).update();
            jdbc.sql("DELETE FROM ask_conversations WHERE user_id = ?").param(u.id()).update();
            jdbc.sql("DELETE FROM finance_consents WHERE user_id = ?").param(u.id()).update();
        });
    }

    // ------------------------------------------------------------------ Admin aggregate-only stats

    public record AdminFinanceStats(long usersWithFacts, long activeFactsCount, long clearFactsCount, long vagueFactsCount,
                                    long askConversationsCount, long askMessagesCount,
                                    long extractionUsageCalls, long askChatUsageCalls) {}

    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    public AdminFinanceStats adminStats(AuthUser u) {
        long users = jdbc.sql("SELECT COUNT(DISTINCT user_id) FROM finance_facts WHERE workspace_id = ? AND status = 'ACTIVE'")
                .param(u.workspaceId()).query(Long.class).single();
        long facts = jdbc.sql("SELECT COUNT(*) FROM finance_facts WHERE workspace_id = ? AND status = 'ACTIVE'")
                .param(u.workspaceId()).query(Long.class).single();
        long clearFacts = jdbc.sql("SELECT COUNT(*) FROM finance_facts WHERE workspace_id = ? AND status = 'ACTIVE' AND clarity = 'CLEAR'")
                .param(u.workspaceId()).query(Long.class).single();
        long vagueFacts = jdbc.sql("SELECT COUNT(*) FROM finance_facts WHERE workspace_id = ? AND status = 'ACTIVE' AND clarity = 'VAGUE'")
                .param(u.workspaceId()).query(Long.class).single();
        long convs = jdbc.sql("SELECT COUNT(*) FROM ask_conversations WHERE workspace_id = ?")
                .param(u.workspaceId()).query(Long.class).single();
        long msgs = jdbc.sql("SELECT COUNT(*) FROM ask_messages am JOIN ask_conversations ac ON ac.id = am.conversation_id WHERE ac.workspace_id = ?")
                .param(u.workspaceId()).query(Long.class).single();
        long ext = jdbc.sql("SELECT COUNT(*) FROM usage_records WHERE other_origin = 'MEMORY_EXTRACTION' AND user_id IN (SELECT id FROM users WHERE workspace_id = ?)")
                .param(u.workspaceId()).query(Long.class).single();
        long askChat = jdbc.sql("SELECT COUNT(*) FROM usage_records WHERE ask_message_id IS NOT NULL AND user_id IN (SELECT id FROM users WHERE workspace_id = ?)")
                .param(u.workspaceId()).query(Long.class).single();
        return new AdminFinanceStats(users, facts, clearFacts, vagueFacts, convs, msgs, ext, askChat);
    }

    // ------------------------------------------------------------------ Helpers

    private void markMessageMemoryEventStatus(long userId, long factId, String newType, String summaryText) {
        List<Map.Entry<Long, List<MemoryEvent>>> rows = jdbc.sql("""
                SELECT am.id, am.memory_events::text AS events
                FROM ask_messages am
                JOIN ask_conversations ac ON ac.id = am.conversation_id
                WHERE ac.user_id = ? AND am.memory_events <> '[]'::jsonb""")
                .param(userId)
                .query((rs, i) -> Map.entry(rs.getLong(1), parseMemoryEvents(rs.getString(2))))
                .list();
        for (var entry : rows) {
            boolean changed = false;
            List<MemoryEvent> updated = new ArrayList<>();
            for (MemoryEvent e : entry.getValue()) {
                if (Objects.equals(e.factId(), factId) && ("SAVED".equals(e.type()) || "VAGUE".equals(e.type()))) {
                    updated.add(new MemoryEvent(newType, e.factId(), e.previousFactId(), e.fieldKey(), e.label(),
                            summaryText, e.confidence(), e.rawValue(), e.period(),
                            "SAVED".equals(newType) ? "CLEAR" : e.clarity()));
                    changed = true;
                } else {
                    updated.add(e);
                }
            }
            if (changed) {
                jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?")
                        .param(Jsons.jsonb(updated)).param(entry.getKey()).update();
            }
        }
    }

    private void updateMessageSuggestion(long userId, long messageId, String fieldKey, String newType,
                                         Long factId, Long prevId, String summaryOverride) {
        String raw = jdbc.sql("""
                SELECT am.memory_events::text
                FROM ask_messages am
                JOIN ask_conversations ac ON ac.id = am.conversation_id
                WHERE am.id = ? AND ac.user_id = ?""")
                .param(messageId).param(userId).query(String.class)
                .optional().orElseThrow(() -> ApiException.notFound("Ask message"));
        List<MemoryEvent> events = parseMemoryEvents(raw);
        List<MemoryEvent> updated = new ArrayList<>();
        for (MemoryEvent e : events) {
            if ("SUGGESTED".equals(e.type()) && fieldKey.equals(e.fieldKey())) {
                updated.add(new MemoryEvent(newType, factId, prevId, e.fieldKey(), e.label(),
                        summaryOverride != null ? summaryOverride : e.summary(), e.confidence(), e.rawValue(), e.period(), "CLEAR"));
            } else {
                updated.add(e);
            }
        }
        jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?").param(Jsons.jsonb(updated)).param(messageId).update();
    }

    public static List<MemoryEvent> parseMemoryEvents(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return Jsons.MAPPER.readValue(json, MEMORY_EVENTS_TYPE);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static FinanceFact mapFact(long id, long userId, String key, Map<String, FinanceField> fmap,
                                       String rawVal, String source, Long srcMsgId, String quote,
                                       double conf, String clarity, String status, Long supersedesId, OffsetDateTime createdAt,
                                       List<FactHistoryEntry> history) {
        FinanceField def = fmap.get(key);
        String label = def != null ? def.label() : humanizeCustomKey(key);
        String group = def != null ? def.group() : "OTHER";
        return new FinanceFact(id, userId, key, label, group, parseFactValueJson(rawVal), source, srcMsgId,
                quote, conf, clarity == null ? "CLEAR" : clarity, status, supersedesId, createdAt, history);
    }

    public static FactValue parseFactValueJson(String raw) {
        if (raw == null || raw.isBlank()) return new FactValue(null, null, "NONE", "");
        JsonNode n = Jsons.read(raw);
        BigDecimal amt = n.hasNonNull("amount") ? n.get("amount").decimalValue() : null;
        String cur = n.hasNonNull("currency") ? n.get("currency").asText() : null;
        String period = n.hasNonNull("period") ? n.get("period").asText() : "NONE";
        String text = n.hasNonNull("text") ? n.get("text").asText() : "";
        return new FactValue(amt, cur, period, text);
    }

    private static FactValue sanitizeFactValue(FactValue candidate, FinanceField def) {
        if (candidate == null) return new FactValue(null, null, def != null ? def.defaultPeriod() : "NONE", "");
        String text = candidate.text() == null ? null : FinanceSafetyFilter.maskSensitiveIds(candidate.text().trim());
        String period = candidate.period() == null || candidate.period().isBlank()
                ? (def != null ? def.defaultPeriod() : "NONE")
                : candidate.period().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MONTHLY", "ANNUAL", "NONE").contains(period)) period = "NONE";
        return new FactValue(candidate.amount(), candidate.currency(), period, text);
    }

    public static String normalizeFieldKey(String raw) {
        if (raw == null || raw.isBlank()) throw ApiException.badRequest("fieldKey is required");
        String k = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        if (!k.matches("^[a-z][a-z0-9_.]{0,95}$")) {
            throw ApiException.badRequest("Invalid fieldKey '" + raw + "'");
        }
        return k;
    }

    private static String normalizeSource(String src) {
        String s = src == null ? "MANUAL" : src.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("FORM", "CHAT", "MANUAL").contains(s)) throw ApiException.badRequest("Invalid source: " + src);
        return s;
    }

    public static String humanizeCustomKey(String key) {
        if (key == null) return "";
        String k = key.startsWith("custom.") ? key.substring("custom.".length()) : key;
        String clean = k.replace('_', ' ').replace('.', ' ').trim();
        if (clean.isEmpty()) return key;
        return Character.toUpperCase(clean.charAt(0)) + clean.substring(1);
    }
}
