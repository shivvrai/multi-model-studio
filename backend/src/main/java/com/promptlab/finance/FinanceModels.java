package com.promptlab.finance;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** Shared records for Finance Ask catalogue, bitemporal facts, chat storage, calculations, and verification chips. */
public final class FinanceModels {
    private FinanceModels() {}

    public record FinanceField(String key, String label, String group, String defaultPeriod, List<String> synonyms) {}

    public record FactValue(BigDecimal amount, String currency, String period, String text) {}

    public record FinanceFact(
            long id,
            long userId,
            String fieldKey,
            String label,
            String group,
            FactValue value,
            String source,
            Long sourceMessageId,
            String quote,
            double confidence,
            String status,
            Long supersedesId,
            OffsetDateTime createdAt,
            List<FactHistoryEntry> history) {}

    public record FactHistoryEntry(long id, FactValue value, String source, OffsetDateTime createdAt, String status) {}

    public record ComputedMetric(String id, String label, String formula, BigDecimal annualAmount, BigDecimal monthlyAmount,
                                 List<Long> factIds, String note) {}

    public record Citation(String refId, String kind, String label, String detail, Long factId, String fieldKey) {}

    public record MemoryEvent(String type, Long factId, Long previousFactId, String fieldKey, String label,
                              String summary, Double confidence, String rawValue, String period) {}

    public record VerificationReport(boolean allVerified, List<String> unverifiedNumbers) {}

    public record AskConversation(long id, long userId, Long promptId, String promptName, Long modelId,
                                  String modelDisplayName, String title, OffsetDateTime createdAt,
                                  OffsetDateTime updatedAt, List<AskMessage> messages) {}

    public record AskMessage(long id, long conversationId, String role, Long modelId, String modelDisplayName,
                             String providerCode, String modelIdentifier, String content, String responseDetail,
                             List<Citation> citations, VerificationReport verification, List<MemoryEvent> memoryEvents,
                             Integer inputTokens, Integer outputTokens, BigDecimal cost, Integer latencyMs,
                             boolean demo, JsonNode rawJson, OffsetDateTime createdAt) {}
}
