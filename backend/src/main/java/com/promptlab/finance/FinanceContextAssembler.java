package com.promptlab.finance;

import com.promptlab.memory.MemoryContextAssembler;
import com.promptlab.memory.MemoryModels.MemoryItem;
import com.promptlab.memory.MemoryModels.MemoryValue;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ChatMessage;

import java.util.List;

/**
 * Compatibility bridge delegating Finance Ask context assembly to {@link MemoryContextAssembler}.
 */
public final class FinanceContextAssembler {
    public record Assembled(String systemPrompt, List<ChatMessage> messages, int droppedHistoryCount, int approxInputTokens) {}

    private FinanceContextAssembler() {}

    public static Assembled assemble(String taskSystemPrompt,
                                     List<FinanceModels.FinanceFact> activeFacts,
                                     List<FinanceModels.ComputedMetric> metrics,
                                     List<ChatMessage> priorMessages,
                                     String question,
                                     ModelInfo model,
                                     int outputCap) {
        List<MemoryItem> mems = activeFacts == null ? List.of() : activeFacts.stream()
                .map(f -> new MemoryItem(
                        f.id(), f.userId(), "FINANCE", f.fieldKey(), f.label(),
                        f.value() != null ? FinanceParser.formatValue(f.value()) : "",
                        MemoryValue.fromFactValue(f.value()),
                        f.clarity(), false, f.source(), null, f.sourceMessageId(), null,
                        f.quote(), f.confidence(), f.status(), f.supersedesId(),
                        f.createdAt(), f.createdAt(), List.of()))
                .toList();
        MemoryContextAssembler.Assembled asm = MemoryContextAssembler.assemble(
                taskSystemPrompt, "Finance", mems, true, metrics, List.of(),
                priorMessages, question, model, outputCap, "TEXT", null);
        String sys = asm.systemPrompt().replaceAll("- \\[M(\\d+)] \\([^)]+\\) ", "- [F$1] ");
        return new Assembled(sys, asm.messages(), asm.droppedHistoryCount(), asm.approxInputTokens());
    }
}
