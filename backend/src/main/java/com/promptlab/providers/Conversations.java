package com.promptlab.providers;

import java.util.ArrayList;
import java.util.List;

final class Conversations {
    private Conversations() {}

    /**
     * Makes a message list acceptable to strict providers: drops blanks, merges consecutive same-role turns,
     * ensures the list starts and ends with a user turn.
     */
    static List<ChatMessage> normalize(List<ChatMessage> in) {
        List<ChatMessage> out = new ArrayList<>();
        for (ChatMessage m : in) {
            if (m.content() == null || m.content().isBlank()) continue;
            String role = "assistant".equals(m.role()) ? "assistant" : "user";
            if (!out.isEmpty() && out.get(out.size() - 1).role().equals(role)) {
                ChatMessage prev = out.remove(out.size() - 1);
                out.add(new ChatMessage(role, prev.content() + "\n\n" + m.content()));
            } else {
                out.add(new ChatMessage(role, m.content()));
            }
        }
        if (!out.isEmpty() && out.get(0).role().equals("assistant")) {
            out.add(0, ChatMessage.user("(Earlier conversation continues below.)"));
        }
        if (out.isEmpty() || !out.get(out.size() - 1).role().equals("user")) {
            throw new ProviderException(ProviderException.Type.INVALID_REQUEST, "The request must end with a user message");
        }
        return out;
    }

    static final String JSON_INSTRUCTION = "Respond with a single valid JSON document only. Do not wrap it in markdown code fences and do not add commentary.";
}
