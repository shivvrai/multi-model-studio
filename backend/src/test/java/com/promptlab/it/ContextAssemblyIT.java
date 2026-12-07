package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Test 13: bounded context, recency window, keyword retrieval of older messages and de-duplication. */
class ContextAssemblyIT extends TestSupport {

    long thread() throws Exception {
        return doPost("creator", "/api/threads", Map.of("title", "Context test"), 201).path("id").asLong();
    }

    void insert(long thread, String role, String content) {
        jdbc.sql("INSERT INTO conversation_messages (thread_id, role, content) VALUES (?,?,?)").param(thread).param(role).param(content).update();
    }

    @Test
    void recentWindowPlusRelevantOlderMessages() throws Exception {
        long t = thread();
        insert(t, "USER", "The employer TAN field must be masked in logs");
        insert(t, "ASSISTANT", "Understood, TAN masking added.");
        for (int i = 0; i < 12; i++) insert(t, i % 2 == 0 ? "USER" : "ASSISTANT", "filler message number " + i);
        JsonNode pkg = doPost("creator", "/api/threads/" + t + "/context-preview", Map.of("message", "Remind me how TAN masking works"), 200);
        assertThat(pkg.path("summary").path("historyMessages").asInt()).isEqualTo(8);
        assertThat(pkg.path("summary").path("olderMessagesRetrieved").asBoolean()).isTrue();
        assertThat(pkg.path("relevant").findValuesAsText("content")).contains("The employer TAN field must be masked in logs");
        assertThat(pkg.path("relevant").size()).isLessThanOrEqualTo(3);
        assertThat(pkg.path("system").asText()).contains("TAN field must be masked");
        assertThat(pkg.path("messages").get(pkg.path("messages").size() - 1).path("content").asText()).isEqualTo("Remind me how TAN masking works");
    }

    @Test
    void staysWithinCharacterBudget() throws Exception {
        setSetting("context.char_budget", "3000");
        long t = thread();
        String big = "salary ".repeat(200); // 1400 chars
        for (int i = 0; i < 10; i++) insert(t, i % 2 == 0 ? "USER" : "ASSISTANT", i + " " + big);
        for (int i = 0; i < 6; i++)
            doPost("creator", "/api/memories", Map.of("scope", "USER", "category", "NOTE", "content", "salary note " + i + " " + "x".repeat(300)), 201);
        JsonNode pkg = doPost("creator", "/api/threads/" + t + "/context-preview", Map.of("message", "what about salary?"), 200);
        JsonNode s = pkg.path("summary");
        assertThat(s.path("trimmed").asBoolean()).isTrue();
        assertThat(s.path("approxChars").asInt()).isLessThanOrEqualTo(3000);
        assertThat(s.path("memories").asInt()).isLessThanOrEqualTo(5);
        assertThat(s.path("approxTokens").asInt()).isPositive();
    }

    @Test
    void duplicatesAreRemoved() throws Exception {
        long t = thread();
        insert(t, "USER", "Extract gross salary please");
        insert(t, "ASSISTANT", "Sure.");
        insert(t, "USER", "Extract gross salary please");
        insert(t, "ASSISTANT", "Done.");
        JsonNode pkg = doPost("creator", "/api/threads/" + t + "/context-preview", Map.of("message", "Extract gross salary please"), 200);
        assertThat(pkg.path("summary").path("duplicatesRemoved").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(pkg.path("history").findValuesAsText("content")).doesNotContain("Extract gross salary please");
        assertThat(pkg.path("summary").path("historyMessages").asInt()).isEqualTo(2);
    }

    @Test
    void summaryAndPinnedMemoryAreIncluded() throws Exception {
        long t = thread();
        doPut("creator", "/api/threads/" + t + "/summary", Map.of("summary", "Goal: extract FY 2024-25 payslips"), 200);
        long id = doPost("creator", "/api/memories", Map.of("scope", "USER", "category", "PREFERENCE", "content", "Answer in bullet points"), 201).path("id").asLong();
        JsonNode before = doPost("creator", "/api/threads/" + t + "/context-preview", Map.of("message", "hello there"), 200);
        assertThat(before.path("summary").path("memories").asInt()).isZero(); // unrelated, unpinned
        doPatch("creator", "/api/memories/" + id, Map.of("pinned", true), 200);
        JsonNode pkg = doPost("creator", "/api/threads/" + t + "/context-preview", Map.of("message", "hello there"), 200);
        assertThat(pkg.path("summary").path("threadSummaryUsed").asBoolean()).isTrue();
        assertThat(pkg.path("summary").path("memories").asInt()).isEqualTo(1);
        assertThat(pkg.path("system").asText()).contains("Goal: extract FY 2024-25 payslips").contains("Answer in bullet points");
    }
}
