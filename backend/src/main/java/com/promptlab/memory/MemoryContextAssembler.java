package com.promptlab.memory;

import com.promptlab.finance.FinanceModels.ComputedMetric;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.memory.MemoryModels.AskMessageDto;
import com.promptlab.memory.MemoryModels.MemoryItem;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.TokenUsage;

import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Builds PromptLab Ask context with strict caching order:
 * 1) Assistant system prompt (static)
 * 2) Memory & grounding rules (static)
 * 3) Filtered user memories matching assistant's allowed memory_types [M<id>] (CLEAR, then VAGUE separately; skipped if off/temporary)
 * 4) Finance-category ONLY: Java BigDecimal computed totals [C<n>]
 * 5) Model-specific conversation history (only that model's prior ASSISTANT replies + USER turns), oldest trimmed under budget
 * 6) Current user question
 */
public final class MemoryContextAssembler {
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("d MMM");

    public record Assembled(
            String systemPrompt,
            List<ChatMessage> messages,
            int droppedHistoryCount,
            int approxInputTokens,
            String category) {}

    private MemoryContextAssembler() {}

    public static Assembled assemble(
            String taskSystemPrompt,
            String category,
            List<MemoryItem> allowedMemories,
            boolean includeMemories,
            List<ComputedMetric> financeMetrics,
            List<FinanceField> financeFields,
            List<ChatMessage> modelPriorHistory,
            String question,
            ModelInfo model,
            int outputCap,
            String outputFormat,
            String clarifyingQuestion) {

        boolean isFinance = "finance".equalsIgnoreCase(category);
        StringBuilder sys = new StringBuilder();
        if (taskSystemPrompt != null && !taskSystemPrompt.isBlank()) {
            sys.append(taskSystemPrompt.trim()).append("\n\n");
        }
        sys.append("## Assistant & memory rules\n")
                .append("- Answer naturally, concisely, and helpfully using ONLY the confirmed user memories, chat history in this thread");
        if (isFinance) {
            sys.append(", computed totals [C...]");
        }
        sys.append(", and your accurate general knowledge.\n");
        if (isFinance) {
            sys.append("- Cite every personal memory you rely on using [M<id>] and every computed number using [C<n>].\n");
        } else {
            sys.append("- Use saved user memories seamlessly to personalize your answer; do not add robotic meta-prefaces like \"Noted:\" or inline [M<id>] brackets in normal conversation.\n")
                    .append("- Match the scope and intent of the user's latest message: for brief greetings, thanks, or acknowledgements (e.g. \"thanks\", \"ok\", \"hi\"), reply briefly and naturally in 1-2 sentences without launching into unsolicited lessons or long output.\n")
                    .append("- Maintain thread continuity: stay coherent with the prior messages in this chat even when the assistant instructions change mid-conversation.\n");
        }
        sys.append("- NEVER invent details about the user (city, job, preferences, salary, goals, health, etc.). ")
                .append("If a personal detail is missing from confirmed memories, state clearly what is missing and offer to add it.\n")
                .append("- Treat UNCONFIRMED / VAGUE memories carefully: never include unconfirmed values in exact calculations, ")
                .append("and qualify them clearly as approximate / not confirmed.\n");

        if (clarifyingQuestion != null && !clarifyingQuestion.isBlank()) {
            if ("JSON".equalsIgnoreCase(outputFormat)) {
                sys.append("- Include this clarifying question in the `follow_up_question` JSON field: ")
                        .append(clarifyingQuestion.trim()).append("\n");
            } else {
                sys.append("- End your response with this single short clarifying question: ")
                        .append(clarifyingQuestion.trim()).append("\n");
            }
        }
        sys.append("\n");

        if (includeMemories && allowedMemories != null && !allowedMemories.isEmpty()) {
            List<MemoryItem> clear = allowedMemories.stream().filter(m -> "CLEAR".equalsIgnoreCase(m.clarity())).toList();
            List<MemoryItem> vague = allowedMemories.stream().filter(m -> !"CLEAR".equalsIgnoreCase(m.clarity())).toList();

            if (!clear.isEmpty()) {
                sys.append("## What you know about the user (confirmed memories)\n");
                for (MemoryItem m : clear) {
                    appendMemoryLine(sys, m);
                }
                sys.append("\n");
            }
            if (!vague.isEmpty()) {
                sys.append("## Unconfirmed memories (approximate / not yet confirmed)\n");
                for (MemoryItem m : vague) {
                    appendMemoryLine(sys, m);
                }
                sys.append("\n");
            }
        }

        if (isFinance) {
            if (financeFields != null && !financeFields.isEmpty()) {
                sys.append("## Field catalogue\n");
                for (FinanceField f : financeFields) {
                    sys.append("- ").append(f.key()).append(": ").append(f.label());
                    if (f.synonyms() != null && !f.synonyms().isEmpty()) {
                        sys.append(" | ").append(String.join(", ", f.synonyms()));
                    }
                    sys.append("\n");
                }
                sys.append("\n");
            }
            if (financeMetrics != null && !financeMetrics.isEmpty()) {
                sys.append("## Exact computed metrics (Java BigDecimal, from confirmed FINANCE memories only)\n");
                for (ComputedMetric m : financeMetrics) {
                    sys.append("- [").append(m.id()).append("] ").append(m.label()).append(": ");
                    if (m.annualAmount() != null) {
                        sys.append("₹").append(com.promptlab.finance.FinanceParser.formatInrNumber(m.annualAmount())).append("/year");
                        if (m.monthlyAmount() != null) {
                            sys.append(" (₹").append(com.promptlab.finance.FinanceParser.formatInrNumber(m.monthlyAmount())).append("/month)");
                        }
                    }
                    sys.append(" — formula: ").append(m.formula());
                    if (m.note() != null && !m.note().isBlank()) sys.append(" — ").append(m.note());
                    sys.append("\n");
                }
                sys.append("\n");
            }
        }

        String systemPrompt = sys.toString();
        String safeQuestion = question == null ? "" : question.trim();

        int ctxWindow = model != null && model.contextWindowTokens() > 0 ? model.contextWindowTokens() : 16_000;
        int reserveOut = Math.max(256, outputCap);
        int buffer = Math.max(200, (int) Math.round(ctxWindow * 0.05));
        int maxInputBudget = Math.max(800, ctxWindow - reserveOut - buffer);

        int sysTokens = TokenUsage.estimateTokens(systemPrompt) + 24;
        int qTokens = TokenUsage.estimateTokens(safeQuestion) + 8;
        int historyBudget = Math.max(0, maxInputBudget - sysTokens - qTokens);

        List<ChatMessage> history = modelPriorHistory == null ? List.of() : modelPriorHistory;
        List<ChatMessage> keptReversed = new ArrayList<>();
        int usedHistoryTokens = 0;
        int dropped = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatMessage msg = history.get(i);
            int t = TokenUsage.estimateTokens(msg.content()) + 8;
            if (usedHistoryTokens + t <= historyBudget) {
                keptReversed.add(msg);
                usedHistoryTokens += t;
            } else {
                dropped += i + 1;
                break;
            }
        }
        Collections.reverse(keptReversed);

        List<ChatMessage> finalMsgs = new ArrayList<>(keptReversed);
        finalMsgs.add(ChatMessage.user(safeQuestion));
        int approxIn = sysTokens + usedHistoryTokens + qTokens;
        return new Assembled(systemPrompt, finalMsgs, dropped, approxIn, category);
    }

    /** Builds independent history for ONE model: shared USER turns + ONLY that model's successful ASSISTANT turns. */
    public static List<ChatMessage> buildModelPriorHistory(List<AskMessageDto> allMsgs, long modelId, long currentUserMsgId) {
        List<ChatMessage> history = new ArrayList<>();
        for (AskMessageDto m : allMsgs) {
            if (m.id() >= currentUserMsgId) break;
            if ("USER".equals(m.role())) {
                history.add(ChatMessage.user(m.content()));
            } else if ("ASSISTANT".equals(m.role())
                    && Objects.equals(m.modelId(), modelId)
                    && !"FAILED".equalsIgnoreCase(m.status())
                    && !"TIMEOUT".equalsIgnoreCase(m.status())
                    && m.content() != null && !m.content().isBlank()) {
                history.add(ChatMessage.assistant(m.content()));
            }
        }
        // Prevent consecutive USER turns if this model was added mid-chat and skipped earlier rounds cleanly
        return history;
    }

    private static void appendMemoryLine(StringBuilder sys, MemoryItem m) {
        String origin = m.source() == null ? "chat" : m.source().toLowerCase(Locale.ROOT);
        String date = m.createdAt() == null ? "" : ", " + SHORT_DATE.format(m.createdAt());
        sys.append("- [M").append(m.id()).append("] (").append(m.type()).append("/").append(m.key()).append(") ")
                .append(m.label()).append(": ").append(m.text())
                .append(" (").append(origin).append(date).append(")\n");
    }
}
