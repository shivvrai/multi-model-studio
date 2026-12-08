package com.promptlab.memory;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.finance.FinanceExtractor;
import com.promptlab.finance.FinanceModels.FinanceFact;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.finance.FinanceParser;
import com.promptlab.memory.MemoryModels.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Array;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * General user-scoped long-term memory repository backed by user_memories, memory_keys, finance_fields,
 * users.memory_enabled, and workspace aggregate telemetry (memory_skip_stats).
 */
@Service("userMemoryService")
public class MemoryService {
    private static final TypeReference<List<MemoryEvent>> MEMORY_EVENTS_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public MemoryService(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    // ------------------------------------------------------------------ Key catalogues

    public List<MemoryKey> listMemoryKeys() {
        return jdbc.sql("""
                SELECT key, memory_type, label, default_period, synonyms, sensitive
                FROM memory_keys
                ORDER BY sort_order, key""")
                .query((rs, i) -> {
                    Array arr = rs.getArray("synonyms");
                    List<String> syns = arr == null ? List.of() : Arrays.asList((String[]) arr.getArray());
                    return new MemoryKey(
                            rs.getString("key"),
                            rs.getString("memory_type"),
                            rs.getString("label"),
                            rs.getString("default_period"),
                            syns,
                            rs.getBoolean("sensitive"));
                }).list();
    }

    public List<FinanceField> listFinanceFields() {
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

    /** Combined catalogue of general memory_keys + finance_fields for UI pickers & Prompt Variable factKey selector. */
    public List<MemoryKey> listAllKeys() {
        List<MemoryKey> out = new ArrayList<>(listMemoryKeys());
        for (FinanceField f : listFinanceFields()) {
            boolean dup = out.stream().anyMatch(k -> k.key().equals(f.key()));
            if (!dup) {
                out.add(new MemoryKey(f.key(), "FINANCE", f.label(), f.defaultPeriod(), f.synonyms(), false));
            }
        }
        return out;
    }

    public Map<String, MemoryKey> allKeyMap() {
        Map<String, MemoryKey> map = new LinkedHashMap<>();
        for (MemoryKey k : listAllKeys()) map.put(k.key(), k);
        return map;
    }

    public Map<String, FinanceField> financeFieldMap() {
        Map<String, FinanceField> map = new LinkedHashMap<>();
        for (FinanceField f : listFinanceFields()) map.put(f.key(), f);
        return map;
    }

    @PreAuthorize("hasRole('ADMIN')")
    public FinanceField upsertFinanceField(FinanceField req) {
        String key = normalizeKey(req.key());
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
        return financeFieldMap().get(key);
    }

    // ------------------------------------------------------------------ User memory toggle (replaces finance_consents)

    public record MemorySettingsView(boolean memoryEnabled) {}

    public boolean isMemoryEnabled(long userId) {
        return jdbc.sql("SELECT memory_enabled FROM users WHERE id = ?")
                .param(userId).query(Boolean.class).optional().orElse(true);
    }

    public MemorySettingsView setMemoryEnabled(AuthUser u, boolean enabled) {
        jdbc.sql("UPDATE users SET memory_enabled = ? WHERE id = ?")
                .param(enabled).param(u.id()).update();
        return new MemorySettingsView(enabled);
    }

    // ------------------------------------------------------------------ Queries

    public List<MemoryItem> listActiveMemories(long userId, List<String> allowedTypes, boolean includeHistory, boolean includeVague) {
        Map<String, MemoryKey> kmap = allKeyMap();
        StringBuilder sql = new StringBuilder("""
                SELECT id, user_id, type, key, text, value::text AS val, clarity, sensitive, source,
                       source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
                       status, supersedes_id, created_at, updated_at
                FROM user_memories
                WHERE user_id = :uid AND status = 'ACTIVE' """);
        if (!includeVague) {
            sql.append(" AND clarity = 'CLEAR' ");
        }
        Map<String, Object> params = new HashMap<>();
        params.put("uid", userId);
        if (allowedTypes != null) {
            if (allowedTypes.isEmpty()) return List.of();
            sql.append(" AND type IN (:types) ");
            params.put("types", allowedTypes.stream().map(t -> t.toUpperCase(Locale.ROOT)).toList());
        }
        sql.append(" ORDER BY clarity ASC, type ASC, id ASC");

        List<MemoryItem> active = jdbc.sql(sql.toString()).params(params)
                .query((rs, i) -> mapItem(rs, kmap, List.of()))
                .list();
        if (!includeHistory || active.isEmpty()) return active;

        Map<String, List<MemoryHistoryEntry>> histByKey = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT id, key, value::text AS val, text, source, created_at, status
                FROM user_memories
                WHERE user_id = ? AND status IN ('SUPERSEDED', 'DELETED')
                ORDER BY id DESC""")
                .param(userId)
                .query((rs, i) -> {
                    String k = rs.getString("key");
                    histByKey.computeIfAbsent(k, x -> new ArrayList<>()).add(new MemoryHistoryEntry(
                            rs.getLong("id"), parseMemoryValueJson(rs.getString("val")),
                            rs.getString("text"), rs.getString("source"),
                            rs.getObject("created_at", OffsetDateTime.class), rs.getString("status")));
                    return null;
                }).list();

        return active.stream()
                .map(m -> new MemoryItem(m.id(), m.userId(), m.type(), m.key(), m.label(), m.text(), m.value(),
                        m.clarity(), m.sensitive(), m.source(), m.sourceConversationId(), m.sourceMessageId(),
                        m.sourceAssistantName(), m.quote(), m.confidence(), m.status(), m.supersedesId(),
                        m.createdAt(), m.updatedAt(), histByKey.getOrDefault(m.key(), List.of())))
                .toList();
    }

    public List<FinanceFact> listActiveFinanceFacts(long userId, boolean includeHistory) {
        Map<String, FinanceField> fmap = financeFieldMap();
        return listActiveMemories(userId, List.of("FINANCE"), includeHistory, true).stream()
                .map(m -> m.toFinanceFact(Optional.ofNullable(fmap.get(m.key())).map(FinanceField::group).orElse("OTHER")))
                .toList();
    }

    public MemoryItem requireOwnedMemory(long userId, long memoryId, boolean includeHistory) {
        Map<String, MemoryKey> kmap = allKeyMap();
        MemoryItem item = jdbc.sql("""
                SELECT id, user_id, type, key, text, value::text AS val, clarity, sensitive, source,
                       source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
                       status, supersedes_id, created_at, updated_at
                FROM user_memories
                WHERE id = ? AND user_id = ? AND status <> 'DELETED'""")
                .param(memoryId).param(userId)
                .query((rs, i) -> mapItem(rs, kmap, List.of()))
                .optional()
                // Strict privacy: even ADMIN gets 404 on another user's memory
                .orElseThrow(() -> ApiException.notFound("Memory"));
        if (!includeHistory) return item;
        List<MemoryHistoryEntry> hist = jdbc.sql("""
                SELECT id, value::text AS val, text, source, created_at, status
                FROM user_memories
                WHERE user_id = ? AND key = ? AND status IN ('SUPERSEDED', 'DELETED')
                ORDER BY id DESC""")
                .param(userId).param(item.key())
                .query((rs, i) -> new MemoryHistoryEntry(
                        rs.getLong("id"), parseMemoryValueJson(rs.getString("val")),
                        rs.getString("text"), rs.getString("source"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getString("status")))
                .list();
        return new MemoryItem(item.id(), item.userId(), item.type(), item.key(), item.label(), item.text(),
                item.value(), item.clarity(), item.sensitive(), item.source(), item.sourceConversationId(),
                item.sourceMessageId(), item.sourceAssistantName(), item.quote(), item.confidence(),
                item.status(), item.supersedesId(), item.createdAt(), item.updatedAt(), hist);
    }

    // ------------------------------------------------------------------ Transactional Upsert & Mutations

    public record UpsertOutcome(FinanceExtractor.ReconcileOutcome outcome, MemoryItem memory, Long previousMemoryId) {}

    public UpsertOutcome upsertMemory(long userId, long workspaceId, String rawType, String rawKey,
                                      String rawText, MemoryValue candidate, String clarityRaw,
                                      boolean sensitive, String source, Long conversationId, Long messageId,
                                      String assistantName, String rawQuote, double confidence) {
        String key = normalizeKey(rawKey);
        Map<String, MemoryKey> kmap = allKeyMap();
        MemoryKey def = kmap.get(key);
        String type = normalizeType(rawType != null && !rawType.isBlank() ? rawType
                : (def != null ? def.memoryType() : "OTHER"));
        String clarity = "VAGUE".equalsIgnoreCase(clarityRaw) ? "VAGUE" : "CLEAR";
        String src = normalizeSource(source);

        if (MemorySafetyFilter.containsSecret(rawQuote) || MemorySafetyFilter.containsSecret(rawText)
                || MemorySafetyFilter.containsSecret(candidate == null ? null : candidate.text())) {
            throw ApiException.badRequest("SAFETY_BLOCK", "For your safety sensitive credentials cannot be saved", List.of());
        }
        MemoryValue cleanValue = sanitizeValue(candidate, def);
        String cleanText = buildSummaryText(rawText, cleanValue, def, key);
        String cleanQuote = clipQuote(MemorySafetyFilter.maskSensitiveIds(rawQuote));
        boolean effSensitive = sensitive || (def != null && def.sensitive())
                || MemorySafetyFilter.isSensitiveCategory(type, key, cleanText);

        return Objects.requireNonNull(tx.execute(txStatus -> {
            MemoryItem existingSameClarity = jdbc.sql("""
                    SELECT id, user_id, type, key, text, value::text AS val, clarity, sensitive, source,
                           source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
                           status, supersedes_id, created_at, updated_at
                    FROM user_memories
                    WHERE user_id = ? AND key = ? AND status = 'ACTIVE' AND clarity = ?
                    ORDER BY id DESC LIMIT 1
                    FOR UPDATE""")
                    .param(userId).param(key).param(clarity)
                    .query((rs, i) -> mapItem(rs, kmap, List.of()))
                    .optional().orElse(null);

            FinanceExtractor.ReconcileOutcome rec = reconcileValues(existingSameClarity, cleanValue, cleanText);
            if (rec == FinanceExtractor.ReconcileOutcome.SKIP) {
                return new UpsertOutcome(FinanceExtractor.ReconcileOutcome.SKIP, existingSameClarity, null);
            }
            Long prevId = null;
            if (existingSameClarity != null) {
                prevId = existingSameClarity.id();
                jdbc.sql("UPDATE user_memories SET status = 'SUPERSEDED', updated_at = now() WHERE id = ?")
                        .param(prevId).update();
            }
            if ("CLEAR".equals(clarity)) {
                jdbc.sql("UPDATE user_memories SET status = 'SUPERSEDED', updated_at = now() WHERE user_id = ? AND key = ? AND status = 'ACTIVE' AND clarity = 'VAGUE'")
                        .param(userId).param(key).update();
            }
            long newId = jdbc.sql("""
                    INSERT INTO user_memories (
                        workspace_id, user_id, type, key, text, value, clarity, sensitive,
                        source, source_conversation_id, source_message_id, source_assistant_name,
                        quote, confidence, status, supersedes_id)
                    VALUES (?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?,?,'ACTIVE',?)
                    RETURNING id""")
                    .param(workspaceId).param(userId).param(type).param(key).param(cleanText)
                    .param(Jsons.write(cleanValue)).param(clarity).param(effSensitive)
                    .param(src).param(conversationId).param(messageId).param(clipName(assistantName))
                    .param(cleanQuote).param(BigDecimal.valueOf(Math.max(0.0, Math.min(1.0, confidence))))
                    .param(prevId)
                    .query(Long.class).single();
            MemoryItem saved = requireOwnedMemory(userId, newId, true);
            return new UpsertOutcome(rec, saved, prevId);
        }));
    }

    /** Records a historical past-tense value (status = SUPERSEDED) without modifying current ACTIVE memory. */
    public void recordPastMemory(long userId, long workspaceId, String type, String rawKey, String rawText,
                                 MemoryValue candidate, Long conversationId, Long messageId, String assistantName,
                                 String rawQuote, double confidence) {
        String key = normalizeKey(rawKey);
        Map<String, MemoryKey> kmap = allKeyMap();
        MemoryKey def = kmap.get(key);
        if (MemorySafetyFilter.containsSecret(rawQuote) || MemorySafetyFilter.containsSecret(rawText)) return;
        MemoryValue cleanValue = sanitizeValue(candidate, def);
        String cleanText = buildSummaryText(rawText, cleanValue, def, key);
        String cleanQuote = clipQuote(MemorySafetyFilter.maskSensitiveIds(rawQuote));
        jdbc.sql("""
                INSERT INTO user_memories (
                    workspace_id, user_id, type, key, text, value, clarity, sensitive,
                    source, source_conversation_id, source_message_id, source_assistant_name,
                    quote, confidence, status, supersedes_id)
                VALUES (?,?,?,?,?,?::jsonb,'CLEAR',FALSE,'CHAT',?,?,?,?,?,'SUPERSEDED',NULL)""")
                .param(workspaceId).param(userId).param(normalizeType(type)).param(key).param(cleanText)
                .param(Jsons.write(cleanValue)).param(conversationId).param(messageId).param(clipName(assistantName))
                .param(cleanQuote).param(BigDecimal.valueOf(Math.max(0.0, Math.min(1.0, confidence))))
                .update();
    }

    public MemoryItem confirmMemory(AuthUser u, long memoryId) {
        return tx.execute(st -> {
            MemoryItem vague = requireOwnedMemory(u.id(), memoryId, true);
            if ("CLEAR".equalsIgnoreCase(vague.clarity())) return vague;
            Long prevClearId = jdbc.sql("""
                    SELECT id FROM user_memories
                    WHERE user_id = ? AND key = ? AND status = 'ACTIVE' AND clarity = 'CLEAR' AND id <> ?
                    FOR UPDATE""")
                    .param(u.id()).param(vague.key()).param(memoryId)
                    .query(Long.class).optional().orElse(null);
            if (prevClearId != null) {
                jdbc.sql("UPDATE user_memories SET status = 'SUPERSEDED', updated_at = now() WHERE id = ?")
                        .param(prevClearId).update();
            }
            jdbc.sql("UPDATE user_memories SET clarity = 'CLEAR', supersedes_id = ?, updated_at = now() WHERE id = ? AND user_id = ?")
                    .param(prevClearId).param(memoryId).param(u.id()).update();
            markMessageMemoryEventStatus(u.id(), memoryId, "SAVED", "Memory updated: " + vague.text());
            return requireOwnedMemory(u.id(), memoryId, true);
        });
    }

    public MemoryItem addManualMemory(AuthUser u, String type, String rawKey, String rawText, String period, Boolean sensitiveFlag) {
        String key = normalizeKey(rawKey);
        Map<String, MemoryKey> kmap = allKeyMap();
        MemoryKey def = kmap.get(key);
        String effType = normalizeType(type != null && !type.isBlank() ? type
                : (def != null ? def.memoryType() : "OTHER"));
        if (rawText == null || rawText.isBlank()) {
            throw ApiException.badRequest("Value is required");
        }
        MemoryValue val;
        if ("FINANCE".equals(effType)) {
            String defPeriod = period != null && !period.isBlank() ? period : (def != null ? def.defaultPeriod() : "NONE");
            val = MemoryValue.fromFactValue(FinanceParser.parse(rawText, defPeriod));
        } else {
            val = new MemoryValue(null, null, "NONE", rawText.trim());
        }
        boolean sens = Boolean.TRUE.equals(sensitiveFlag) || (def != null && def.sensitive());
        return upsertMemory(u.id(), u.workspaceId(), effType, key, rawText.trim(), val, "CLEAR", sens,
                "MANUAL", null, null, null, rawText.trim(), 1.0).memory();
    }

    public MemoryItem editManualMemory(AuthUser u, long memoryId, String rawText, String period) {
        MemoryItem cur = requireOwnedMemory(u.id(), memoryId, false);
        if (rawText == null || rawText.isBlank()) {
            throw ApiException.badRequest("Value is required");
        }
        MemoryValue val;
        if ("FINANCE".equalsIgnoreCase(cur.type())) {
            MemoryKey def = allKeyMap().get(cur.key());
            String defPeriod = period != null && !period.isBlank() ? period
                    : (cur.value() != null && cur.value().period() != null ? cur.value().period()
                    : (def != null ? def.defaultPeriod() : "NONE"));
            val = MemoryValue.fromFactValue(FinanceParser.parse(rawText, defPeriod));
        } else {
            val = new MemoryValue(null, null, "NONE", rawText.trim());
        }
        return upsertMemory(u.id(), u.workspaceId(), cur.type(), cur.key(), rawText.trim(), val, "CLEAR", cur.sensitive(),
                "MANUAL", null, null, null, rawText.trim(), 1.0).memory();
    }

    public void deleteMemory(AuthUser u, long memoryId) {
        requireOwnedMemory(u.id(), memoryId, false);
        jdbc.sql("UPDATE user_memories SET status = 'DELETED', updated_at = now() WHERE id = ? AND user_id = ?")
                .param(memoryId).param(u.id()).update();
    }

    public Optional<MemoryItem> deleteActiveByKey(long userId, String key) {
        Map<String, MemoryKey> kmap = allKeyMap();
        List<MemoryItem> existing = jdbc.sql("""
                SELECT id, user_id, type, key, text, value::text AS val, clarity, sensitive, source,
                       source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
                       status, supersedes_id, created_at, updated_at
                FROM user_memories
                WHERE user_id = ? AND key = ? AND status = 'ACTIVE'""")
                .param(userId).param(key)
                .query((rs, i) -> mapItem(rs, kmap, List.of()))
                .list();
        if (existing.isEmpty()) return Optional.empty();
        jdbc.sql("UPDATE user_memories SET status = 'DELETED', updated_at = now() WHERE user_id = ? AND key = ? AND status = 'ACTIVE'")
                .param(userId).param(key).update();
        return Optional.of(existing.get(0));
    }

    /** Undoes a saved memory: marks it DELETED and restores its supersedes_id predecessor back to ACTIVE. */
    public Optional<MemoryItem> undoMemory(AuthUser u, long memoryId) {
        return tx.execute(st -> {
            record Row(long id, Long supersedesId) {}
            Row row = jdbc.sql("SELECT id, supersedes_id FROM user_memories WHERE id = ? AND user_id = ? FOR UPDATE")
                    .param(memoryId).param(u.id())
                    .query((rs, i) -> new Row(rs.getLong(1), (Long) rs.getObject(2)))
                    .optional()
                    .orElseThrow(() -> ApiException.notFound("Memory"));

            jdbc.sql("UPDATE user_memories SET status = 'DELETED', updated_at = now() WHERE id = ? AND user_id = ?")
                    .param(memoryId).param(u.id()).update();

            Optional<MemoryItem> restored = Optional.empty();
            if (row.supersedesId() != null) {
                int updated = jdbc.sql("UPDATE user_memories SET status = 'ACTIVE', updated_at = now() WHERE id = ? AND user_id = ? AND status = 'SUPERSEDED'")
                        .param(row.supersedesId()).param(u.id()).update();
                if (updated > 0) {
                    restored = Optional.of(requireOwnedMemory(u.id(), row.supersedesId(), false));
                }
            }
            markMessageMemoryEventStatus(u.id(), memoryId, "UNDONE", "Undone");
            return restored;
        });
    }

    public MemoryItem confirmSuggestion(AuthUser u, long messageId, String type, String key,
                                        String rawValue, String period, Boolean sensitive) {
        if (!isMemoryEnabled(u.id())) {
            throw ApiException.badRequest("Turn Memory ON to save suggested memories");
        }
        String normKey = normalizeKey(key);
        MemoryKey def = allKeyMap().get(normKey);
        String effType = normalizeType(type != null && !type.isBlank() ? type
                : (def != null ? def.memoryType() : "OTHER"));
        MemoryValue val = "FINANCE".equals(effType)
                ? MemoryValue.fromFactValue(FinanceParser.parse(rawValue, period != null && !period.isBlank() ? period : (def != null ? def.defaultPeriod() : "NONE")))
                : new MemoryValue(null, null, "NONE", rawValue);
        boolean isSens = Boolean.TRUE.equals(sensitive) || MemorySafetyFilter.isSensitiveCategory(effType, normKey, rawValue);
        UpsertOutcome out = upsertMemory(u.id(), u.workspaceId(), effType, normKey, rawValue, val, "CLEAR", isSens,
                "CHAT", null, messageId, null, rawValue, 0.90);
        updateMessageSuggestion(u.id(), messageId, normKey, "SAVED", out.memory().id(), out.previousMemoryId(),
                "Memory updated: " + out.memory().text());
        return out.memory();
    }

    public void dismissSuggestion(AuthUser u, long messageId, String key) {
        updateMessageSuggestion(u.id(), messageId, normalizeKey(key), "DISMISSED", null, null, "Ignored");
    }

    public void deleteAllUserChats(AuthUser u) {
        tx.executeWithoutResult(st -> {
            jdbc.sql("UPDATE user_memories SET source_conversation_id = NULL, source_message_id = NULL WHERE user_id = ?")
                    .param(u.id()).update();
            jdbc.sql("DELETE FROM ask_conversations WHERE user_id = ?").param(u.id()).update();
        });
    }

    public void deleteAllUserData(AuthUser u) {
        tx.executeWithoutResult(st -> {
            jdbc.sql("DELETE FROM user_memories WHERE user_id = ?").param(u.id()).update();
            jdbc.sql("DELETE FROM ask_conversations WHERE user_id = ?").param(u.id()).update();
            jdbc.sql("UPDATE users SET memory_enabled = TRUE WHERE id = ?").param(u.id()).update();
        });
    }

    public Map<String, Object> exportUserData(AuthUser u) {
        Map<String, MemoryKey> kmap = allKeyMap();
        List<MemoryItem> memories = jdbc.sql("""
                SELECT id, user_id, type, key, text, value::text AS val, clarity, sensitive, source,
                       source_conversation_id, source_message_id, source_assistant_name, quote, confidence,
                       status, supersedes_id, created_at, updated_at
                FROM user_memories
                WHERE user_id = ?
                ORDER BY created_at DESC, id DESC""")
                .param(u.id()).query((rs, i) -> mapItem(rs, kmap, List.of())).list();
        List<Map<String, Object>> chats = jdbc.sql("""
                SELECT id, title, temporary, created_at, updated_at
                FROM ask_conversations
                WHERE user_id = ?
                ORDER BY updated_at DESC""")
                .param(u.id())
                .query((rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("title", rs.getString("title"));
                    m.put("temporary", rs.getBoolean("temporary"));
                    m.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
                    m.put("updatedAt", rs.getObject("updated_at", OffsetDateTime.class));
                    return m;
                }).list();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exportedAt", OffsetDateTime.now());
        out.put("username", u.username());
        out.put("memoryEnabled", isMemoryEnabled(u.id()));
        out.put("memories", memories);
        out.put("conversations", chats);
        return out;
    }

    public void recordSkipStat(long workspaceId, String reason) {
        if (!"OTHER".equals(reason) && !"HYPOTHETICAL".equals(reason)) return;
        jdbc.sql("""
                INSERT INTO memory_skip_stats (workspace_id, reason, total_count)
                VALUES (?, ?, 1)
                ON CONFLICT (workspace_id, reason) DO UPDATE SET total_count = memory_skip_stats.total_count + 1""")
                .param(workspaceId).param(reason).update();
    }

    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    public AdminMemoryStats adminStats(AuthUser u) {
        long usersWithOn = jdbc.sql("SELECT COUNT(*) FROM users WHERE workspace_id = ? AND memory_enabled = TRUE")
                .param(u.workspaceId()).query(Long.class).single();
        Map<String, Long> byType = new LinkedHashMap<>();
        for (MemoryType t : MemoryType.values()) byType.put(t.name(), 0L);
        jdbc.sql("""
                SELECT type, COUNT(*) AS cnt
                FROM user_memories
                WHERE workspace_id = ? AND status = 'ACTIVE'
                GROUP BY type""")
                .param(u.workspaceId())
                .query((rs, i) -> {
                    byType.put(rs.getString("type"), rs.getLong("cnt"));
                    return null;
                }).list();
        long vague = jdbc.sql("""
                SELECT COUNT(*) FROM user_memories
                WHERE workspace_id = ? AND status = 'ACTIVE' AND clarity = 'VAGUE'""")
                .param(u.workspaceId()).query(Long.class).single();
        long skippedOther = jdbc.sql("""
                SELECT COALESCE(total_count, 0) FROM memory_skip_stats
                WHERE workspace_id = ? AND reason = 'OTHER'""")
                .param(u.workspaceId()).query(Long.class).optional().orElse(0L);
        long skippedHyp = jdbc.sql("""
                SELECT COALESCE(total_count, 0) FROM memory_skip_stats
                WHERE workspace_id = ? AND reason = 'HYPOTHETICAL'""")
                .param(u.workspaceId()).query(Long.class).optional().orElse(0L);
        return new AdminMemoryStats(usersWithOn, byType, vague, skippedOther, skippedHyp);
    }

    // ------------------------------------------------------------------ Helpers

    private void markMessageMemoryEventStatus(long userId, long memoryId, String newType, String summaryText) {
        Map<Long, String> byMsg = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT am.id, am.memory_events::text
                FROM ask_messages am
                JOIN ask_conversations ac ON ac.id = am.conversation_id
                WHERE ac.user_id = ? AND am.memory_events IS NOT NULL AND jsonb_array_length(am.memory_events) > 0""")
                .param(userId)
                .query((rs, i) -> {
                    byMsg.put(rs.getLong(1), rs.getString(2));
                    return null;
                }).list();

        for (var entry : byMsg.entrySet()) {
            List<MemoryEvent> events = parseMemoryEvents(entry.getValue());
            boolean changed = false;
            List<MemoryEvent> updated = new ArrayList<>();
            for (MemoryEvent e : events) {
                Long eid = e.memoryId() != null ? e.memoryId() : e.factId();
                if (eid != null && eid == memoryId) {
                    updated.add(new MemoryEvent(
                            newType, eid, e.previousMemoryId() != null ? e.previousMemoryId() : e.previousFactId(),
                            e.memoryType(), e.key() != null ? e.key() : e.fieldKey(), e.label(),
                            summaryText, e.confidence(), e.rawValue(), e.period(),
                            "SAVED".equals(newType) ? "CLEAR" : e.clarity(), e.sensitive()));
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

    private void updateMessageSuggestion(long userId, long messageId, String key, String newType,
                                         Long memId, Long prevId, String summaryOverride) {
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
            String ek = e.key() != null ? e.key() : e.fieldKey();
            if ("SUGGESTED".equals(e.type()) && key.equals(ek)) {
                updated.add(new MemoryEvent(
                        newType, memId, prevId, e.memoryType(), ek, e.label(),
                        summaryOverride != null ? summaryOverride : e.summary(),
                        e.confidence(), e.rawValue(), e.period(), "CLEAR", e.sensitive()));
            } else {
                updated.add(e);
            }
        }
        jdbc.sql("UPDATE ask_messages SET memory_events = ? WHERE id = ?")
                .param(Jsons.jsonb(updated)).param(messageId).update();
    }

    public static List<MemoryEvent> parseMemoryEvents(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return Jsons.MAPPER.readValue(json, MEMORY_EVENTS_TYPE);
        } catch (Exception e) {
            return List.of();
        }
    }

    public static FinanceExtractor.ReconcileOutcome reconcileValues(MemoryItem existing, MemoryValue candVal, String candText) {
        if (existing == null || !"ACTIVE".equals(existing.status())) return FinanceExtractor.ReconcileOutcome.ADD;
        MemoryValue prev = existing.value();
        if (prev != null && candVal != null && prev.amount() != null && candVal.amount() != null) {
            boolean sameAmount = prev.amount().compareTo(candVal.amount()) == 0;
            String p1 = prev.period() == null ? "NONE" : prev.period().toUpperCase(Locale.ROOT);
            String p2 = candVal.period() == null ? "NONE" : candVal.period().toUpperCase(Locale.ROOT);
            return (sameAmount && p1.equals(p2)) ? FinanceExtractor.ReconcileOutcome.SKIP : FinanceExtractor.ReconcileOutcome.UPDATE;
        }
        String pt = prev != null && prev.text() != null && !prev.text().isBlank() ? prev.text().trim() : existing.text();
        String ct = candVal != null && candVal.text() != null && !candVal.text().isBlank() ? candVal.text().trim() : candText;
        if (pt != null && ct != null && pt.equalsIgnoreCase(ct.trim())) {
            return FinanceExtractor.ReconcileOutcome.SKIP;
        }
        if (existing.text() != null && candText != null && existing.text().equalsIgnoreCase(candText.trim())) {
            return FinanceExtractor.ReconcileOutcome.SKIP;
        }
        return FinanceExtractor.ReconcileOutcome.UPDATE;
    }

    private MemoryItem mapItem(java.sql.ResultSet rs, Map<String, MemoryKey> kmap, List<MemoryHistoryEntry> hist) throws java.sql.SQLException {
        String key = rs.getString("key");
        MemoryKey def = kmap.get(key);
        String label = def != null ? def.label() : MemoryExtractor.humanizeKey(key);
        return new MemoryItem(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("type"),
                key,
                label,
                rs.getString("text"),
                parseMemoryValueJson(rs.getString("val")),
                rs.getString("clarity"),
                rs.getBoolean("sensitive"),
                rs.getString("source"),
                (Long) rs.getObject("source_conversation_id"),
                (Long) rs.getObject("source_message_id"),
                rs.getString("source_assistant_name"),
                rs.getString("quote"),
                rs.getDouble("confidence"),
                rs.getString("status"),
                (Long) rs.getObject("supersedes_id"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                hist);
    }

    public static MemoryValue parseMemoryValueJson(String raw) {
        if (raw == null || raw.isBlank()) return new MemoryValue(null, null, "NONE", "");
        JsonNode n = Jsons.read(raw);
        BigDecimal amt = n.hasNonNull("amount") ? n.get("amount").decimalValue() : null;
        String cur = n.hasNonNull("currency") ? n.get("currency").asText() : null;
        String period = n.hasNonNull("period") ? n.get("period").asText() : "NONE";
        String text = n.hasNonNull("text") ? n.get("text").asText() : "";
        return new MemoryValue(amt, cur, period, text);
    }

    private static MemoryValue sanitizeValue(MemoryValue cand, MemoryKey def) {
        if (cand == null) return new MemoryValue(null, null, def != null ? def.defaultPeriod() : "NONE", "");
        String txt = cand.text() == null ? null : MemorySafetyFilter.maskSensitiveIds(cand.text().trim());
        String period = cand.period() == null || cand.period().isBlank()
                ? (def != null ? def.defaultPeriod() : "NONE")
                : cand.period().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MONTHLY", "ANNUAL", "NONE").contains(period)) period = "NONE";
        return new MemoryValue(cand.amount(), cand.currency(), period, txt);
    }

    private static String buildSummaryText(String rawText, MemoryValue val, MemoryKey def, String key) {
        String label = def != null ? def.label() : MemoryExtractor.humanizeKey(key);
        String base;
        if (val != null && val.amount() != null) {
            base = label + ": " + FinanceParser.formatValue(val.toFactValue());
        } else if (rawText != null && !rawText.isBlank()) {
            base = MemorySafetyFilter.maskSensitiveIds(rawText.trim());
        } else if (val != null && val.text() != null && !val.text().isBlank()) {
            base = label + ": " + val.text();
        } else {
            base = label;
        }
        return base.length() <= 400 ? base : base.substring(0, 397) + "...";
    }

    public static String normalizeKey(String raw) {
        if (raw == null || raw.isBlank()) throw ApiException.badRequest("key is required");
        String k = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        if (!k.matches("^[a-z][a-z0-9_.]{0,95}$")) {
            throw ApiException.badRequest("Invalid memory key '" + raw + "'");
        }
        return k;
    }

    public static String normalizeType(String raw) {
        if (raw == null || raw.isBlank()) return "OTHER";
        String t = raw.trim().toUpperCase(Locale.ROOT);
        if (!MemoryType.isValid(t)) {
            throw ApiException.badRequest("Invalid memory type '" + raw + "'");
        }
        return t;
    }

    private static String normalizeSource(String src) {
        String s = src == null ? "MANUAL" : src.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("FORM", "CHAT", "MANUAL", "MIGRATED").contains(s)) {
            throw ApiException.badRequest("Invalid memory source: " + src);
        }
        return s;
    }

    private static String clipQuote(String q) {
        if (q == null) return null;
        String s = q.replaceAll("\\s+", " ").trim();
        return s.length() <= 200 ? s : s.substring(0, 197) + "...";
    }

    private static String clipName(String n) {
        if (n == null || n.isBlank()) return null;
        String s = n.trim();
        return s.length() <= 160 ? s : s.substring(0, 160);
    }
}
