package com.promptlab.context;

import com.promptlab.providers.ChatMessage;

import java.util.List;

/** Exactly what will be (or was) sent to a model for one turn, plus a summary for the UI. */
public record ContextPackage(String system, List<ChatMessage> messages, Summary summary, List<Item> history, List<Item> relevant,
                             List<MemoryRef> memories, String threadSummary) {

    public record Item(long messageId, String role, String modelIdentifier, String content, boolean truncated) {}

    public record MemoryRef(long id, String scope, String category, String content, boolean pinned) {}

    public record Summary(int historyMessages, int relevantMessages, int memories, boolean threadSummaryUsed,
                          boolean olderMessagesRetrieved, int approxChars, int approxTokens, int charBudget, boolean trimmed,
                          int duplicatesRemoved, List<String> notes) {}
}
