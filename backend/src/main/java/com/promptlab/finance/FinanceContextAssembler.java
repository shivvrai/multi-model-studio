package com.promptlab.finance;

import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.TokenUsage;

import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Builds grounded prompts for Finance Ask:
 * 1) task system prompt
 * 2) grounding rules
 * 3) ACTIVE user profile facts [F<id>] (never dropped)
 * 4) computed Java metrics [C<n>] (never dropped)
 * 5) trimmed conversation history (oldest messages dropped first under budget)
 * 6) current user question
 */
public final class FinanceContextAssembler {
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("d MMM");

    public record Assembled(String systemPrompt, List<ChatMessage> messages, int droppedHistoryCount, int approxInputTokens) {}

    private FinanceContextAssembler() {}

    public static Assembled assemble(String taskSystemPrompt,
                                     List<FinanceModels.FinanceFact> activeFacts,
                                     List<FinanceModels.ComputedMetric> metrics,
                                     List<ChatMessage> priorMessages,
                                     String question,
                                     ModelInfo model,
                                     int outputCap) {
        return assemble(taskSystemPrompt, activeFacts, metrics, priorMessages, question, model, outputCap, null);
    }

    public static Assembled assemble(String taskSystemPrompt,
                                     List<FinanceModels.FinanceFact> activeFacts,
                                     List<FinanceModels.ComputedMetric> metrics,
                                     List<ChatMessage> priorMessages,
                                     String question,
                                     ModelInfo model,
                                     int outputCap,
                                     String clarifyingQuestion) {
        return assemble(taskSystemPrompt, null, activeFacts, metrics, List.of(), priorMessages, question, model, outputCap, clarifyingQuestion);
    }

    public static Assembled assemble(String taskSystemPrompt,
                                     String userDisplayName,
                                     List<FinanceModels.FinanceFact> activeFacts,
                                     List<FinanceModels.ComputedMetric> metrics,
                                     List<FinanceModels.FinanceField> catalogue,
                                     List<ChatMessage> priorMessages,
                                     String question,
                                     ModelInfo model,
                                     int outputCap,
                                     String clarifyingQuestion) {
        StringBuilder sys = new StringBuilder();
        if (taskSystemPrompt != null && !taskSystemPrompt.isBlank()) {
            sys.append(taskSystemPrompt.trim()).append("\n\n");
        }
        sys.append("## Grounding rules\n")
                .append("- Answer using ONLY the saved CLEAR profile facts [F...], computed totals [C...], and messages from this chat.\n")
                .append("- Cite every number with its [F<id>] or [C<n>] source id.\n")
                .append("- Show calculations step by step using the given metrics.\n")
                .append("- NEVER include VAGUE / unconfirmed facts in exact totals. If mentioning one, phrase it as \"approximately ₹X, from what you said in chat (not confirmed)\".\n")
                .append("- If a requested field is missing from [F...] and the conversation, state exactly which field is missing, offer to add it, and NEVER invent or estimate numbers.\n\n");

        List<FinanceModels.FinanceFact> clearFacts = new ArrayList<>();
        List<FinanceModels.FinanceFact> vagueFacts = new ArrayList<>();
        if (activeFacts != null) {
            for (FinanceModels.FinanceFact f : activeFacts) {
                if ("VAGUE".equalsIgnoreCase(f.clarity())) vagueFacts.add(f);
                else clearFacts.add(f);
            }
        }

        sys.append("## User finance profile (ACTIVE facts)\n");
        if (userDisplayName != null && !userDisplayName.isBlank()) {
            sys.append("- Consumer: ").append(userDisplayName.trim()).append("\n");
        }
        if (clearFacts.isEmpty()) {
            sys.append("- (no confirmed finance facts yet)\n");
        } else {
            for (FinanceModels.FinanceFact f : clearFacts) {
                String date = f.createdAt() == null ? "" : ", " + SHORT_DATE.format(f.createdAt());
                sys.append("- [F").append(f.id()).append("] ")
                        .append(f.label()).append(" (").append(f.fieldKey()).append("): ")
                        .append(FinanceParser.formatValue(f.value()))
                        .append(" (from ").append(f.source().toLowerCase(Locale.ROOT)).append(date).append(")\n");
            }
        }

        if (!vagueFacts.isEmpty()) {
            sys.append("\n## Unconfirmed / vague details (do NOT use in exact totals)\n");
            for (FinanceModels.FinanceFact f : vagueFacts) {
                sys.append("- [F").append(f.id()).append("] ")
                        .append(f.label()).append(" (").append(f.fieldKey()).append("): approximately ")
                        .append(FinanceParser.formatValue(f.value()))
                        .append(" (from what you said in chat, not confirmed)\n");
            }
        }

        sys.append("\n## Computed totals (BigDecimal)\n");
        if (metrics == null || metrics.isEmpty()) {
            sys.append("- (no computed totals available yet)\n");
        } else {
            for (FinanceModels.ComputedMetric m : metrics) {
                sys.append("- [").append(m.id()).append("] ").append(m.label()).append(": ₹")
                        .append(FinanceParser.formatInrNumber(m.annualAmount())).append("/year (₹")
                        .append(FinanceParser.formatInrNumber(m.monthlyAmount())).append("/month) = ")
                        .append(m.formula());
                if (m.note() != null) sys.append(" — ").append(m.note());
                sys.append("\n");
            }
        }

        if (clarifyingQuestion != null && !clarifyingQuestion.isBlank()) {
            sys.append("\n## Clarifying question to append at the end of your reply\n")
                    .append("- End your response with this single short clarifying question: ")
                    .append(clarifyingQuestion.trim()).append("\n");
        }

        if (catalogue != null && !catalogue.isEmpty()) {
            sys.append("\n## Field catalogue\n");
            for (FinanceModels.FinanceField cf : catalogue) {
                sys.append("- ").append(cf.key()).append(": ").append(cf.label());
                if (cf.synonyms() != null && !cf.synonyms().isEmpty()) {
                    sys.append(" | ").append(String.join(", ", cf.synonyms()));
                }
                sys.append("\n");
            }
        }

        String finalSys = sys.toString();
        int ctxWindow = model == null ? 128_000 : model.contextWindowTokens();
        int budgetTokens = Math.max(256, (int) Math.floor((ctxWindow - Math.max(0, outputCap)) * 0.95));

        List<ChatMessage> keptHistory = new ArrayList<>(priorMessages == null ? List.of() : priorMessages);
        int dropped = 0;
        while (!keptHistory.isEmpty()) {
            List<ChatMessage> candidate = new ArrayList<>(keptHistory);
            candidate.add(ChatMessage.user(question));
            int tokens = TokenUsage.estimateTokens(model == null ? null : model.providerCode(),
                    model == null ? null : model.modelIdentifier(), finalSys, candidate);
            if (tokens <= budgetTokens) break;
            keptHistory.remove(0); // drop oldest history message first; never drop facts or metrics
            dropped++;
        }

        List<ChatMessage> finalMsgs = new ArrayList<>(keptHistory);
        finalMsgs.add(ChatMessage.user(question));
        int finalTokens = TokenUsage.estimateTokens(model == null ? null : model.providerCode(),
                model == null ? null : model.modelIdentifier(), finalSys, finalMsgs);
        return new Assembled(finalSys, List.copyOf(finalMsgs), dropped, finalTokens);
    }
}
