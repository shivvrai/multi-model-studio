package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.compare.CompareJudge;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Integration tests for editable compare responses, admin curation, and manual/edited golden sets. */
class CompareEditableGoldenIT extends TestSupport {

    @BeforeEach
    void cleanArena() {
        jdbc.sql("TRUNCATE arena_replies, arena_turns, arena_sessions RESTART IDENTITY CASCADE").update();
        setMode("DEMO");
    }

    @Test
    void editReplyResetAndCustomGoldenAndManualEntry() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        // Creator starts a compare session and asks a question
        JsonNode session = doPost("creator", "/api/compare-chats",
                Map.of("title", "Tax comparison", "modelIds", List.of(m1, m2)), 201);
        long sid = session.path("id").asLong();

        JsonNode turn = doPost("creator", "/api/compare-chats/" + sid + "/turns",
                Map.of("question", "What is section 80C limit?"), 201);
        long turnId = turn.path("id").asLong();

        JsonNode r1 = doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m1 + "?retry=false", null, 200);
        doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m2 + "?retry=false", null, 200);
        long reply1Id = r1.path("id").asLong();
        String original = r1.path("content").asText();

        // Creator edits model 1's response; original_content is preserved
        JsonNode editedReply = doPut("creator", "/api/compare-chats/answers/" + reply1Id,
                Map.of("content", "Section 80C allows up to Rs 1,50,000 per financial year."), 200);
        assertThat(editedReply.path("edited").asBoolean()).isTrue();
        assertThat(editedReply.path("originalContent").asText()).isEqualTo(original);
        assertThat(editedReply.path("content").asText()).contains("1,50,000");

        // Mark edited model 1 as best -> golden set reflects edited text and EDITED source
        JsonNode bestTurn = doPut("creator", "/api/compare-chats/turns/" + turnId + "/best", Map.of("modelId", m1), 200);
        assertThat(bestTurn.path("goldenSource").asText()).isEqualTo("EDITED");

        // Admin views creator's session via allTeam and refines the preferred golden answer directly
        JsonNode allTeamList = doGet("admin", "/api/compare-chats?allTeam=true", 200);
        assertThat(allTeamList).hasSize(1);

        JsonNode curatedTurn = doPut("admin", "/api/compare-chats/turns/" + turnId + "/golden",
                Map.of("goldenAnswer", "Section 80C limit is Rs 1,50,000 under the old tax regime.", "bestModelId", m1), 200);
        assertThat(curatedTurn.path("goldenSource").asText()).isEqualTo("EDITED");
        assertThat(curatedTurn.path("goldenAnswer").asText()).contains("old tax regime");

        // Admin adds a manual Q&A entry directly to the golden set
        JsonNode manual = doPost("admin", "/api/compare-chats/" + sid + "/golden/manual",
                Map.of("question", "What is section 80D?", "referenceAnswer", "Deduction for medical insurance premiums."), 201);
        long manualTurnId = manual.path("turnId").asLong();
        assertThat(manual.path("goldenSource").asText()).isEqualTo("MANUAL");
        assertThat(manual.path("bestModelName").asText()).isEqualTo("Manual entry");

        // Normal chat detail still shows only the 1 chat turn (manual entry stays in Golden set)
        JsonNode detail = doGet("creator", "/api/compare-chats/" + sid, 200);
        assertThat(detail.path("turns")).hasSize(1);
        assertThat(detail.path("session").path("goldenCount").asLong()).isEqualTo(2L);

        // Golden list returns both the manual entry and the admin-curated model turn
        JsonNode golden = doGet("creator", "/api/compare-chats/golden?sessionId=" + sid, 200);
        assertThat(golden).hasSize(2);
        assertThat(golden.get(0).path("goldenSource").asText()).isEqualTo("MANUAL");
        assertThat(golden.get(1).path("referenceAnswer").asText()).contains("old tax regime");

        // Exporting to an LLM eval suite includes both cases
        JsonNode suite = doPost("creator", "/api/compare-chats/golden/eval-suite",
                Map.of("name", "Curated Tax Golden", "sessionId", sid), 201);
        assertThat(suite.path("cases")).hasSize(2);

        // Resetting model 1's reply restores original content; clearing manual entry removes it
        JsonNode resetReply = doPut("creator", "/api/compare-chats/answers/" + reply1Id, Map.of("reset", true), 200);
        assertThat(resetReply.path("edited").asBoolean()).isFalse();
        assertThat(resetReply.path("content").asText()).isEqualTo(original);

        Map<String, Object> clearBody = new HashMap<>();
        clearBody.put("modelId", null);
        doPut("admin", "/api/compare-chats/turns/" + manualTurnId + "/best", clearBody, 200);
        assertThat(doGet("creator", "/api/compare-chats/golden?sessionId=" + sid, 200)).hasSize(1);
    }

    @Test
    void archivedComparisonBlocksAllMutationsAndNullModelIdsReturnBadRequest() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        // Null inside modelIds -> 400 (not 500)
        doPost("creator", "/api/compare-chats", Map.of("modelIds", Arrays.asList(m1, null)), 400);

        JsonNode session = doPost("creator", "/api/compare-chats",
                Map.of("title", "Archivable", "modelIds", List.of(m1, m2)), 201);
        long sid = session.path("id").asLong();
        JsonNode turn = doPost("creator", "/api/compare-chats/" + sid + "/turns", Map.of("question", "Hi?"), 201);
        long turnId = turn.path("id").asLong();
        JsonNode r1 = doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m1 + "?retry=false", null, 200);
        doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m2 + "?retry=false", null, 200);
        long reply1Id = r1.path("id").asLong();

        // Judge without configured judge -> 400
        doPost("creator", "/api/compare-chats/turns/" + turnId + "/judge", Map.of(), 400);

        // Archive session -> every mutating endpoint returns 400 "This comparison is archived"
        doPatch("creator", "/api/compare-chats/" + sid, Map.of("archived", true), 200);
        String msg = "This comparison is archived";
        assertThat(doPost("creator", "/api/compare-chats/" + sid + "/turns", Map.of("question", "Again"), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m1 + "?retry=true", null, 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPost("creator", "/api/compare-chats/turns/" + turnId + "/judge", Map.of("judgeModelId", m2), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPut("creator", "/api/compare-chats/turns/" + turnId + "/best", Map.of("modelId", m1), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPut("creator", "/api/compare-chats/answers/" + reply1Id, Map.of("content", "edited"), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPut("creator", "/api/compare-chats/turns/" + turnId + "/golden", Map.of("goldenAnswer", "gold"), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPost("creator", "/api/compare-chats/" + sid + "/golden/manual",
                Map.of("question", "q2", "referenceAnswer", "a2"), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPut("creator", "/api/compare-chats/answers/" + reply1Id + "/rating", Map.of("rating", 1), 400).path("message").asText()).isEqualTo(msg);
        assertThat(doPatch("creator", "/api/compare-chats/" + sid, Map.of("title", "Renamed"), 400).path("message").asText()).isEqualTo(msg);

        // Restoring works and allows mutating again
        doPatch("creator", "/api/compare-chats/" + sid, Map.of("archived", false), 200);
        doPut("creator", "/api/compare-chats/answers/" + reply1Id, Map.of("content", "Restored edit"), 200);

        // Also create a session referencing a custom model to ensure TestSupport.resetMutableData cleans arena_* cleanly
        long custom = doPost("admin", "/api/models",
                Map.of("providerCode", "openai", "modelIdentifier", "tmp-arena-custom"), 201).path("id").asLong();
        doPost("creator", "/api/compare-chats",
                Map.of("title", "Custom model compare", "modelIds", List.of(m1, custom), "judgeModelId", custom), 201);
    }

    @Test
    void adminViewingTeamCompareCannotExportOtherUsersSessionsToEvalSuite() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        JsonNode creatorSession = doPost("creator", "/api/compare-chats",
                Map.of("title", "Creator Private Session", "modelIds", List.of(m1, m2)), 201);
        long csid = creatorSession.path("id").asLong();
        doPost("creator", "/api/compare-chats/" + csid + "/golden/manual",
                Map.of("question", "Confidential creator Q?", "referenceAnswer", "Creator reference"), 201);

        // Admin can still view creator's session and golden set via allTeam
        assertThat(doGet("admin", "/api/compare-chats?allTeam=true", 200)).hasSize(1);
        assertThat(doGet("admin", "/api/compare-chats/golden?allTeam=true", 200)).hasSize(1);

        // Exporting creator's session directly fails with 403
        doPost("admin", "/api/compare-chats/golden/eval-suite",
                Map.of("name", "Forbidden export", "sessionId", csid), 403);

        // Admin also creates an own session + manual golden item, then exports with allTeam=true
        JsonNode adminSession = doPost("admin", "/api/compare-chats",
                Map.of("title", "Admin Own Session", "modelIds", List.of(m1, m2)), 201);
        long asid = adminSession.path("id").asLong();
        doPost("admin", "/api/compare-chats/" + asid + "/golden/manual",
                Map.of("question", "Admin own Q?", "referenceAnswer", "Admin reference"), 201);

        JsonNode exported = doPost("admin", "/api/compare-chats/golden/eval-suite",
                Map.of("name", "Admin Scoped Export", "allTeam", true), 201);
        assertThat(exported.path("cases")).hasSize(1);
        assertThat(exported.path("cases").get(0).path("name").asText()).isEqualTo("Admin own Q?");
    }

    @Test
    void selfJudgedComparisonAndScoreboardAreFlagged() throws Exception {
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        JsonNode session = doPost("creator", "/api/compare-chats",
                Map.of("title", "Self judge check", "modelIds", List.of(m1, m2), "judgeModelId", m1), 201);
        assertThat(session.path("selfJudged").asBoolean()).isTrue();
        long sid = session.path("id").asLong();

        long turnId = doPost("creator", "/api/compare-chats/" + sid + "/turns", Map.of("question", "2+2?"), 201)
                .path("id").asLong();
        doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m1 + "?retry=false", null, 200);
        doPost("creator", "/api/compare-chats/turns/" + turnId + "/answers/" + m2 + "?retry=false", null, 200);
        JsonNode judged = doPost("creator", "/api/compare-chats/turns/" + turnId + "/judge", Map.of(), 200);
        assertThat(judged.path("selfJudged").asBoolean()).isTrue();
        assertThat(judged.path("judgePromptVersion").asText()).isEqualTo(CompareJudge.JUDGE_PROMPT_VERSION);

        JsonNode stats = doGet("creator", "/api/compare-chats/stats?sessionId=" + sid, 200);
        assertThat(stats.path("selfJudged").asBoolean()).isTrue();
        for (JsonNode m : stats.path("models")) {
            assertThat(m.path("selfJudged").asBoolean()).isEqualTo(m.path("modelId").asLong() == m1);
        }
    }
}
