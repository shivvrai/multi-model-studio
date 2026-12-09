package com.promptlab.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.finance.FinanceModels;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** Shared records for general long-term user memories, key catalogue, events, and aggregate admin stats. */
public final class MemoryModels {
    private MemoryModels() {}

    public enum MemoryType {
        PROFILE, PREFERENCE, WORK, EDUCATION, PERSONAL, GOAL, HEALTH, FINANCE, OTHER;

        public static boolean isValid(String raw) {
            if (raw == null || raw.isBlank()) return false;
            try {
                valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
                return true;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }

    public record MemoryKey(String key, String memoryType, String label, String defaultPeriod,
                            List<String> synonyms, boolean sensitive) {}

    public record MemoryValue(BigDecimal amount, String currency, String period, String text) {
        public FinanceModels.FactValue toFactValue() {
            return new FinanceModels.FactValue(amount, currency, period, text);
        }

        public static MemoryValue fromFactValue(FinanceModels.FactValue fv) {
            if (fv == null) return new MemoryValue(null, null, "NONE", "");
            return new MemoryValue(fv.amount(), fv.currency(), fv.period(), fv.text());
        }
    }

    public record MemoryHistoryEntry(long id, MemoryValue value, String text, String source,
                                     OffsetDateTime createdAt, String status) {}

    public record MemoryItem(
            long id,
            long userId,
            String type,
            String key,
            String label,
            String text,
            MemoryValue value,
            String clarity,
            boolean sensitive,
            String source,
            Long sourceConversationId,
            Long sourceMessageId,
            String sourceAssistantName,
            String quote,
            double confidence,
            String status,
            Long supersedesId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            List<MemoryHistoryEntry> history) {

        public FinanceModels.FinanceFact toFinanceFact(String financeGroup) {
            List<FinanceModels.FactHistoryEntry> fHist = history == null ? List.of() : history.stream()
                    .map(h -> new FinanceModels.FactHistoryEntry(h.id(), h.value().toFactValue(), h.source(), h.createdAt(), h.status()))
                    .toList();
            return new FinanceModels.FinanceFact(
                    id, userId, key, label, financeGroup != null ? financeGroup : "OTHER",
                    value != null ? value.toFactValue() : new FinanceModels.FactValue(null, null, "NONE", text),
                    source, sourceMessageId, quote, confidence, clarity, status, supersedesId, createdAt, fHist
            );
        }
    }

    /** Memory change / suggestion / safety notice attached cleanly to a turn's user message. */
    public record MemoryEvent(
            String type,          // SAVED | VAGUE | SUGGESTED | UNDONE | SAFETY_SKIP | FORGOT | DISMISSED
            Long memoryId,
            Long previousMemoryId,
            Long factId,          // compatibility alias of memoryId
            Long previousFactId,  // compatibility alias of previousMemoryId
            String memoryType,
            String key,
            String fieldKey,      // compatibility alias of key
            String label,
            String summary,
            Double confidence,
            String rawValue,
            String period,
            String clarity,
            boolean sensitive) {

        public MemoryEvent(String type, Long memoryId, Long previousMemoryId, String memoryType, String key,
                           String label, String summary, Double confidence, String rawValue, String period,
                           String clarity, boolean sensitive) {
            this(type, memoryId, previousMemoryId, memoryId, previousMemoryId,
                    memoryType, key, key, label, summary, confidence, rawValue, period, clarity, sensitive);
        }
    }

    public record AdminMemoryStats(
            long usersWithMemoryOn,
            Map<String, Long> memoriesByType,
            long vagueCount,
            long skippedOtherCount,
            long skippedHypotheticalCount) {}

    public record AskConversationSummary(
            long id,
            long userId,
            Long promptId,
            String promptName,
            String promptCategory,
            String promptIcon,
            Long modelId,
            String modelDisplayName,
            String title,
            boolean temporary,
            boolean pinned,
            int totalInputTokens,
            int totalOutputTokens,
            BigDecimal totalCost,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            List<AskMessageDto> messages) {
        public AskConversationSummary(
                long id, long userId, Long promptId, String promptName, String promptCategory,
                String promptIcon, Long modelId, String modelDisplayName, String title,
                boolean temporary, int totalInputTokens, int totalOutputTokens, BigDecimal totalCost,
                OffsetDateTime createdAt, OffsetDateTime updatedAt, List<AskMessageDto> messages) {
            this(id, userId, promptId, promptName, promptCategory, promptIcon, modelId, modelDisplayName,
                    title, temporary, false, totalInputTokens, totalOutputTokens, totalCost, createdAt, updatedAt, messages);
        }
    }

    public record AskMessageDto(
            long id,
            long conversationId,
            String role,
            Long modelId,
            String modelDisplayName,
            String providerCode,
            String modelIdentifier,
            String content,
            String responseDetail,
            String outputFormat,
            String status,
            String errorMessage,
            String structuredOutputMode,
            String jsonParseStatus,
            String schemaValidationStatus,
            List<String> schemaErrors,
            String clarifyKey,
            List<FinanceModels.Citation> citations,
            FinanceModels.VerificationReport verification,
            List<MemoryEvent> memoryEvents,
            Integer inputTokens,
            Integer outputTokens,
            BigDecimal cost,
            Integer latencyMs,
            Integer ttftMs,
            Boolean rating,
            boolean demo,
            JsonNode rawJson,
            OffsetDateTime createdAt) {}
}
