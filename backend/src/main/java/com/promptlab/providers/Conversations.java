package com.promptlab.providers;

import java.util.ArrayList;
import java.util.List;

final class Conversations {
    private Conversations() {}

    static final String UNANSWERED_TURN_PLACEHOLDER = "(No reply was saved for this turn.)";

    /**
     * Makes a message list acceptable to strict providers: drops blanks, preserves separate unanswered user turns by
     * inserting a placeholder assistant bridge (instead of merging separate turns into one prompt), merges consecutive
     * assistant turns, and ensures the list starts and ends with a user turn.
     */
    static List<ChatMessage> normalize(List<ChatMessage> in) {
        List<ChatMessage> out = new ArrayList<>();
        for (ChatMessage m : in) {
            if (m.content() == null || m.content().isBlank()) continue;
            String role = "assistant".equals(m.role()) ? "assistant" : "user";
            if (!out.isEmpty() && out.get(out.size() - 1).role().equals(role)) {
                if ("user".equals(role)) {
                    out.add(ChatMessage.assistant(UNANSWERED_TURN_PLACEHOLDER));
                    out.add(new ChatMessage(role, m.content()));
                } else {
                    ChatMessage prev = out.remove(out.size() - 1);
                    out.add(new ChatMessage(role, prev.content() + "\n\n" + m.content()));
                }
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

    /**
     * The JSON instructions to append to the system prompt. Without native structured output (JSON_MODE or PROMPT_ONLY)
     * the model would never see the schema, so it is written into the prompt; in NATIVE_SCHEMA mode the provider already
     * receives it through the API and it is not sent twice. Validation after the call stays strict either way.
     */
    static String jsonInstruction(ProviderRequest r, String mode) {
        if (r == null || !r.wantsJson()) return "";
        if (r.schema() == null || r.schema().isNull() || "NATIVE_SCHEMA".equals(mode)) return JSON_INSTRUCTION;
        String schema;
        try {
            schema = com.promptlab.common.Jsons.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(r.schema());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            schema = r.schema().toString();
        }
        return JSON_INSTRUCTION + "\n\nYour JSON must follow this JSON Schema exactly: use these exact field names, include every "
                + "required key, and use enum values exactly as written (they are case-sensitive).\n<json_schema>\n" + schema
                + "\n</json_schema>";
    }
}
