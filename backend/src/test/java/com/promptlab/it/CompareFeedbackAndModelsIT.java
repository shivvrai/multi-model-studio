package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Integration tests for Compare Chat feedback (thumbs up/down + comments), model swaps, and Improvements workflow. */
class CompareFeedbackAndModelsIT extends TestSupport {

    @BeforeEach
    void setupMode() {
        setMode("DEMO");
    }

    @Test
    void compareFeedbackStoresVoteCommentPromptAndAllowsChangingVote() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        long promptId = doPost("creator", "/api/prompts", Map.of(
                "name", "Tax Help Prompt",
                "systemInstructions", "Answer Indian tax questions concisely.",
                "userTemplate", "Question: {{question}}",
                "outputFormat", "TEXT"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + promptId + "/status", Map.of("status", "APPROVED"), 200);

        // Writer starts a compare session linked to the prompt
        JsonNode session = doPost("writer", "/api/compare-chats", Map.of(
                "title", "Tax Q&A",
                "modelIds", List.of(m1, m2),
                "promptId", promptId), 201);
        long sid = session.path("id").asLong();
        assertThat(session.path("promptId").asLong()).isEqualTo(promptId);
        assertThat(session.path("systemPrompt").asText()).isEqualTo("Answer Indian tax questions concisely.");

        JsonNode turn = doPost("writer", "/api/compare-chats/" + sid + "/turns",
                Map.of("question", "What is section 80CCD(1B)?"), 201);
        long turnId = turn.path("id").asLong();
        JsonNode r1 = doPost("writer", "/api/compare-chats/turns/" + turnId + "/answers/" + m1 + "?retry=false", null, 200);
        long r1Id = r1.path("id").asLong();

        // Comments over 500 chars are rejected with 400
        String tooLong = "a".repeat(501);
        doPut("writer", "/api/compare-chats/answers/" + r1Id + "/rating", Map.of("rating", -1, "comment", tooLong), 400);

        // Writer votes thumbs down with comment (max 500 chars)
        String note = "Too verbose and missed NPS additional Rs 50,000 limit.";
        JsonNode down = doPut("writer", "/api/compare-chats/answers/" + r1Id + "/rating",
                Map.of("rating", -1, "comment", note), 200);
        assertThat(down.path("userRating").asInt()).isEqualTo(-1);
        assertThat(down.path("userComment").asText()).isEqualTo(note);

        // Verify stored snapshot fields in compare_feedback
        Map<String, Object> row = jdbc.sql("""
                SELECT vote, comment, prompt_id, model_id, system_prompt_snapshot, question_snapshot
                FROM compare_feedback WHERE reply_id = ?""")
                .param(r1Id).query().singleRow();
        assertThat(((Number) row.get("vote")).intValue()).isEqualTo(-1);
        assertThat(row.get("comment")).isEqualTo(note);
        assertThat(((Number) row.get("prompt_id")).longValue()).isEqualTo(promptId);
        assertThat(((Number) row.get("model_id")).longValue()).isEqualTo(m1);
        assertThat(row.get("system_prompt_snapshot")).isEqualTo("Answer Indian tax questions concisely.");
        assertThat(row.get("question_snapshot")).isEqualTo("What is section 80CCD(1B)?");

        // Writer can change vote to thumbs up (clears negative comment) and back to clear (0)
        JsonNode up = doPut("writer", "/api/compare-chats/answers/" + r1Id + "/rating", Map.of("rating", 1), 200);
        assertThat(up.path("userRating").asInt()).isEqualTo(1);
        assertThat(up.path("userComment").isNull()).isTrue();

        Map<String, Object> clearBody = new HashMap<>();
        clearBody.put("rating", 0);
        JsonNode cleared = doPut("writer", "/api/compare-chats/answers/" + r1Id + "/rating", clearBody, 200);
        assertThat(cleared.path("userRating").isNull()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM compare_feedback WHERE reply_id = ?").param(r1Id).query(Long.class).single()).isZero();

        // Consumer is NOT allowed in Compare Chat (403)
        doPut("consumer", "/api/compare-chats/answers/" + r1Id + "/rating", Map.of("rating", 1), 403);
    }

    @Test
    void changingModelsPreservesOldAnswersSendsNewQuestionsToCurrentSetAndCanAskNewModel() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");
        long m3 = modelId("gpt-5-nano");
        long m4 = modelId("claude-sonnet-5-5");

        long sid = doPost("creator", "/api/compare-chats", Map.of(
                "title", "Model switching chat",
                "modelIds", List.of(m1, m2)), 201).path("id").asLong();

        // Turn 1 goes to [m1, m2]
        long t1 = doPost("creator", "/api/compare-chats/" + sid + "/turns",
                Map.of("question", "What is PPF lock-in period?"), 201).path("id").asLong();
        String originalM2Text = doPost("creator", "/api/compare-chats/turns/" + t1 + "/answers/" + m2 + "?retry=false", null, 200)
                .path("content").asText();
        doPost("creator", "/api/compare-chats/turns/" + t1 + "/answers/" + m1 + "?retry=false", null, 200);

        // Cannot drop below 2 models
        doPatch("creator", "/api/compare-chats/" + sid, Map.of("modelIds", List.of(m1)), 400);

        // Swap m2 -> m3 and add m4 -> [m1, m3, m4]
        JsonNode updated = doPatch("creator", "/api/compare-chats/" + sid, Map.of("modelIds", List.of(m1, m3, m4)), 200);
        assertThat(updated.path("modelIds")).hasSize(3);

        // Turn 2 goes to current set [m1, m3, m4] (not removed m2)
        JsonNode t2 = doPost("creator", "/api/compare-chats/" + sid + "/turns",
                Map.of("question", "What is EPF contribution rate?"), 201);
        assertThat(t2.path("replies").findValuesAsText("modelIdentifier"))
                .containsExactlyInAnyOrder("gpt-6-luna", "gpt-5-nano", "claude-sonnet-5-5");

        // Ask newly added m3 to answer earlier Turn 1
        JsonNode backfilled = doPost("creator", "/api/compare-chats/turns/" + t1 + "/ask-model/" + m3, null, 200);
        assertThat(backfilled.path("status").asText()).isEqualTo("COMPLETE");
        assertThat(backfilled.path("modelIdentifier").asText()).isEqualTo("gpt-5-nano");

        // Removed model m2 cannot be asked for Turn 1 again while removed (400)
        doPost("creator", "/api/compare-chats/turns/" + t1 + "/ask-model/" + m2, null, 400);

        // Turn 1 still preserves original m2 answer with its model label alongside m1 and m3
        JsonNode detail = doGet("creator", "/api/compare-chats/" + sid, 200);
        JsonNode turn1Replies = detail.path("turns").get(0).path("replies");
        assertThat(turn1Replies).hasSize(3);
        JsonNode savedM2 = null;
        for (JsonNode r : turn1Replies) {
            if (r.path("modelId").asLong() == m2) savedM2 = r;
        }
        assertThat(savedM2).isNotNull();
        assertThat(savedM2.path("modelDisplayName").asText()).isEqualTo("Claude Haiku 5.5");
        assertThat(savedM2.path("content").asText()).isEqualTo(originalM2Text);
    }
}
