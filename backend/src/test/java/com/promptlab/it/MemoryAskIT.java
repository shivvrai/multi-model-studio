package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.memory.AskChatService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

class MemoryAskIT extends TestSupport {

    @Autowired private AskChatService askChatService;

    private List<JsonNode> performSse(String user, String url, Object body) throws Exception {
        MvcResult pending = mvc.perform(post(url)
                        .with(httpBasic(user, PW))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(15_000);
        MvcResult completed = mvc.perform(asyncDispatch(pending)).andReturn();
        assertThat(completed.getResponse().getStatus()).isEqualTo(200);
        String raw = completed.getResponse().getContentAsString();
        List<JsonNode> events = new ArrayList<>();
        for (String line : raw.split("\n")) {
            if (line.startsWith("data:")) {
                String json = line.substring(5).trim();
                if (!json.isEmpty()) events.add(mapper.readTree(json));
            }
        }
        return events;
    }

    private JsonNode awaitExtraction(String user, long convId, long msgId) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        JsonNode res;
        do {
            res = doGet(user, "/api/ask/conversations/" + convId + "/messages/" + msgId, 200);
            if (!res.path("extractionPending").asBoolean(false)) return res.path("message");
            Thread.sleep(30);
        } while (System.currentTimeMillis() < deadline);
        return res.path("message");
    }

    private long createAssistant(String name, String category, List<String> memoryTypes) throws Exception {
        JsonNode created = doPost("admin", "/api/prompts", Map.of(
                "name", name,
                "description", name + " desc",
                "category", category,
                "memoryTypes", memoryTypes,
                "memoryWrite", true,
                "systemInstructions", "Help the user using allowed memories only.",
                "userTemplate", "{{question}}",
                "variables", List.of(Map.of("name", "question", "label", "Question", "type", "LONG_TEXT", "required", true, "defaultValue", "Hi")),
                "outputFormat", "TEXT"), 201);
        long pid = created.path("id").asLong();
        doPut("admin", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);
        return pid;
    }

    @Test
    void crossAssistantScopeIsolationTemporaryChatsAnd24hPurge() throws Exception {
        setMode("DEMO");
        long sciencePid = createAssistant("Science Tutor IT", "Science", List.of("PROFILE", "PREFERENCE", "EDUCATION"));
        long financePid = createAssistant("Finance Helper IT", "Finance", List.of("PROFILE", "FINANCE", "WORK"));
        long m1 = modelId("gpt-6-luna");

        // Save salary (FINANCE) + general background via Finance Helper
        doPost("consumer", "/api/memory", Map.of("type", "FINANCE", "key", "gross_salary", "text", "120000", "period", "MONTHLY"), 200);
        JsonNode finStart = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", financePid, "modelIds", List.of(m1),
                "values", Map.of("question", "I'm a nursing student in Pune and prefer short answers")
        ), 200);
        long finConvId = finStart.path("conversation").path("id").asLong();
        var evFin = performSse("consumer", "/api/ask/conversations/" + finConvId + "/messages/stream",
                Map.of("replyToLast", true, "modelIds", List.of(m1)));
        long userMsgId = evFin.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("userMessageId").asLong();
        awaitExtraction("consumer", finConvId, userMsgId);

        // Open Science Tutor -> MUST use nursing student + short style, MUST NOT leak Finance salary!
        JsonNode sciStart = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", sciencePid, "modelIds", List.of(m1),
                "values", Map.of("question", "Explain osmosis")
        ), 200);
        long sciConvId = sciStart.path("conversation").path("id").asLong();
        var evSci1 = performSse("consumer", "/api/ask/conversations/" + sciConvId + "/messages/stream",
                Map.of("replyToLast", true, "modelIds", List.of(m1)));
        String sciAnswer1 = evSci1.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("content").asText();
        assertThat(sciAnswer1.toLowerCase()).contains("nursing");
        assertThat(sciAnswer1).doesNotContain("1,20,000").doesNotContain("120000");

        var evSci2 = performSse("consumer", "/api/ask/conversations/" + sciConvId + "/messages/stream",
                Map.of("content", "What is my salary?", "modelIds", List.of(m1)));
        String sciAnswer2 = evSci2.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("content").asText();
        assertThat(sciAnswer2.toLowerCase()).contains("don't see");

        // Temporary chat -> reads NO memory, saves NO memory, and auto-purges after 24h
        JsonNode tempStart = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", financePid, "modelIds", List.of(m1), "temporary", true,
                "values", Map.of("question", "I moved to Atlantis. What is my net pay?")
        ), 200);
        long tempConvId = tempStart.path("conversation").path("id").asLong();
        assertThat(tempStart.path("conversation").path("temporary").asBoolean()).isTrue();
        var evTemp = performSse("consumer", "/api/ask/conversations/" + tempConvId + "/messages/stream",
                Map.of("replyToLast", true, "modelIds", List.of(m1)));
        String tempAns = evTemp.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("content").asText();
        assertThat(tempAns.toLowerCase()).contains("missing");
        assertThat(doGet("consumer", "/api/memory", 200)).noneMatch(m -> m.path("text").asText().contains("Atlantis"));

        jdbc.sql("UPDATE ask_conversations SET created_at = now() - interval '25 hours' WHERE id = ?").param(tempConvId).update();
        int purged = askChatService.purgeExpiredTemporaryChats();
        assertThat(purged).isEqualTo(1);
        doGet("consumer", "/api/ask/conversations/" + tempConvId, 404);
        doGet("consumer", "/api/ask/conversations/" + sciConvId, 200);
    }

    @Test
    void multiModelParallelRetryContinueJsonSwitchSensitiveConfirmationForgetAndAdminStats() throws Exception {
        setMode("DEMO");
        long generalPid = createAssistant("General IT", "Other", List.of("PROFILE", "PREFERENCE", "WORK", "EDUCATION", "PERSONAL", "GOAL", "HEALTH", "OTHER"));
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");

        // 1. Pre-send estimate for 2 models
        JsonNode est = doPost("consumer", "/api/ask/estimate", Map.of(
                "promptId", generalPid,
                "modelIds", List.of(m1, m2),
                "content", "Summarize my goals cleanly",
                "responseDetail", "MEDIUM",
                "outputFormat", "TEXT"
        ), 200);
        assertThat(est.path("models").size()).isEqualTo(2);

        // 2. Multi-model parallel run where anthropic uses flaky injection -> fails first time, Retry fixes it!
        JsonNode start = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", generalPid, "modelIds", List.of(m1, m2),
                "values", Map.of("question", "Check [[demo:flaky:anthropic]] health allergy test")
        ), 200);
        long convId = start.path("conversation").path("id").asLong();
        var cmpEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("replyToLast", true, "modelIds", List.of(m1, m2), "responseDetail", "MEDIUM", "outputFormat", "TEXT"));
        JsonNode doneCmp = cmpEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(doneCmp.path("messages").size()).isEqualTo(2);

        long failedId = -1;
        long okId = -1;
        for (JsonNode msg : doneCmp.path("messages")) {
            if ("FAILED".equals(msg.path("status").asText())) failedId = msg.path("id").asLong();
            else okId = msg.path("id").asLong();
        }
        assertThat(failedId).isGreaterThan(0);
        assertThat(okId).isGreaterThan(0);

        // Retry only the failed model -> succeeds in place!
        var retryEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/" + failedId + "/retry/stream",
                Map.of("responseDetail", "MEDIUM", "outputFormat", "TEXT"));
        JsonNode retried = retryEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message");
        assertThat(retried.path("status").asText()).isEqualTo("SUCCEEDED");

        // Run LLM-as-judge across the 2 succeeded replies on that turn!
        long turnUserId = doneCmp.path("userMessageId").asLong();
        JsonNode verdict = doPost("consumer", "/api/ask/conversations/" + convId + "/turns/" + turnUserId + "/judge",
                Map.of("rubric", "Prefer concise accuracy"), 200);
        assertThat(verdict.path("ratings").size()).isEqualTo(2);
        assertThat(verdict.path("bestModelId").asLong()).isGreaterThan(0);
        assertThat(verdict.path("judgeModelName").asText()).isNotBlank();

        // 3. Switch to JSON output -> valid schema JSON validated by backend
        var jsonEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "My goal is run a 5k. I'm allergic to peanuts", "modelIds", List.of(m1), "outputFormat", "JSON"));
        JsonNode jsonDone = jsonEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        JsonNode jsonReply = jsonDone.path("message");
        assertThat(jsonReply.path("outputFormat").asText()).isEqualTo("JSON");
        assertThat(jsonReply.path("jsonParseStatus").asText()).isEqualTo("VALID");
        assertThat(jsonReply.path("schemaValidationStatus").asText()).isEqualTo("VALID");

        // Verify sensitive allergy NOT stored automatically -> SUGGESTED chip returned; Confirm saves it!
        long jUserId = jsonDone.path("userMessageId").asLong();
        JsonNode userMsgFinal = awaitExtraction("consumer", convId, jUserId);
        assertThat(doGet("consumer", "/api/memory", 200)).noneMatch(m -> "HEALTH".equals(m.path("type").asText()));
        assertThat(userMsgFinal.path("memoryEvents")).anyMatch(e ->
                "SUGGESTED".equals(e.path("type").asText()) && "HEALTH".equals(e.path("memoryType").asText()));
        doPost("consumer", "/api/memory/confirm-suggestion", Map.of(
                "messageId", jUserId, "type", "HEALTH", "key", "health_notes",
                "rawValue", "Allergic to peanuts", "sensitive", true
        ), 200);
        assertThat(doGet("consumer", "/api/memory", 200)).anyMatch(m -> "HEALTH".equals(m.path("type").asText()) && m.path("sensitive").asBoolean());

        // 4. Rate answer (-1) -> stored in compare_feedback & continue with primary model
        doPut("consumer", "/api/ask/messages/" + okId + "/rating", Map.of("vote", -1), 200);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM compare_feedback WHERE ask_message_id = ?").param(okId).query(Long.class).single()).isEqualTo(1);
        doPut("consumer", "/api/ask/conversations/" + convId + "/primary-model", Map.of("modelId", m1), 200);

        // 5. "I moved to Delhi" -> "Forget that" removes it
        var moveEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "I moved to Delhi", "modelIds", List.of(m1)));
        awaitExtraction("consumer", convId, moveEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("userMessageId").asLong());
        assertThat(doGet("consumer", "/api/memory", 200)).anyMatch(m -> "city".equals(m.path("key").asText()) && m.path("text").asText().contains("Delhi"));

        var forgetEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "Forget that", "modelIds", List.of(m1)));
        awaitExtraction("consumer", convId, forgetEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("userMessageId").asLong());
        assertThat(doGet("consumer", "/api/memory", 200)).noneMatch(m -> m.path("text").asText().contains("Delhi"));

        // 6. Bank account number never stored + third party skip increments aggregate admin stats with zero PII
        var badEv = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "My friend earns 90 lakh and my bank account number is 123456789012", "modelIds", List.of(m1)));
        JsonNode badUser = awaitExtraction("consumer", convId, badEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("userMessageId").asLong());
        assertThat(badUser.path("memoryEvents")).anyMatch(e -> "SAFETY_SKIP".equals(e.path("type").asText()));
        assertThat(doGet("consumer", "/api/memory", 200).toString()).doesNotContain("123456789012").doesNotContain("90 lakh");

        JsonNode stats = doGet("admin", "/api/memory/admin/stats", 200);
        assertThat(stats.path("usersWithMemoryOn").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(stats.toString()).doesNotContain("peanuts").doesNotContain("Delhi");

        // 7. Export JSON & Delete chats keeping memory
        JsonNode export = doGet("consumer", "/api/memory/export", 200);
        assertThat(export.path("memories")).isNotEmpty();
        assertThat(export.path("conversations")).isNotEmpty();

        doDelete("consumer", "/api/memory/chats", 200);
        assertThat(doGet("consumer", "/api/ask/conversations", 200)).isEmpty();
        assertThat(doGet("consumer", "/api/memory", 200)).isNotEmpty();
    }

    @Test
    void generalAssistantRemembersNameWithFillersAndInterestTopic() throws Exception {
        setMode("DEMO");
        Long generalPid = jdbc.sql("SELECT id FROM prompts WHERE lower(name) = 'general assistant'")
                .query(Long.class).optional().orElse(null);
        if (generalPid != null) {
            String[] memTypes = jdbc.sql("SELECT memory_types FROM prompts WHERE id = ?")
                    .param(generalPid).query(String[].class).single();
            assertThat(List.of(memTypes)).contains("PROFILE", "PERSONAL");
        } else {
            generalPid = createAssistant("General Assistant Transcript IT", "Other",
                    List.of("PROFILE", "PREFERENCE", "WORK", "EDUCATION", "PERSONAL", "GOAL", "OTHER"));
        }
        long m1 = modelId("gpt-6-luna");
        doPost("consumer", "/api/memory", Map.of("type", "EDUCATION", "key", "education_level", "text", "Nursing student"), 200);

        // Turn 1: mention interest topic + ask quantum physics
        JsonNode start = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", generalPid, "modelIds", List.of(m1),
                "values", Map.of("question", "hi my ineterset topic is physcis can you tell me some abou quantum physcis and how it works")
        ), 200);
        long convId = start.path("conversation").path("id").asLong();
        var ev1 = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("replyToLast", true, "modelIds", List.of(m1)));
        JsonNode done1 = ev1.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(done1.path("message").path("content").asText().toLowerCase()).contains("quantum");
        awaitExtraction("consumer", convId, done1.path("userMessageId").asLong());

        // Turn 2: ask about interest topic (even with typo)
        var ev2 = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "can you tell mey interset topic", "modelIds", List.of(m1)));
        JsonNode done2 = ev2.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(done2.path("message").path("content").asText().toLowerCase()).contains("physcis");

        // Turn 3: introduce name with filler phrase
        var ev3 = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "my name is by te way asha", "modelIds", List.of(m1)));
        JsonNode done3 = ev3.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        awaitExtraction("consumer", convId, done3.path("userMessageId").asLong());
        assertThat(doGet("consumer", "/api/memory", 200))
                .anyMatch(m -> "name".equals(m.path("key").asText()) && "Asha".equals(m.path("text").asText()));

        // Turn 4: recall name cleanly without filler words
        var ev4 = performSse("consumer", "/api/ask/conversations/" + convId + "/messages/stream",
                Map.of("content", "what is my name", "modelIds", List.of(m1)));
        JsonNode done4 = ev4.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        String nameAns = done4.path("message").path("content").asText();
        assertThat(nameAns).contains("Asha");
        assertThat(nameAns.toLowerCase()).doesNotContain("by te");
    }

    @Test
    void personalAssistantIsStrictlyPrivateToOwnerAndUsableOnlyByOwner() throws Exception {
        setMode("DEMO");
        long m1 = modelId("gpt-6-luna");

        // 1. Consumer creates a private personal assistant
        JsonNode created = doPost("consumer", "/api/ask/personal-assistants", Map.of(
                "name", "My Private Coach",
                "description", "Only for consumer",
                "systemInstructions", "Help me practice concise Python answers.",
                "memoryWrite", true
        ), 200);
        long pid = created.path("id").asLong();
        assertThat(created.path("name").asText()).isEqualTo("My Private Coach");

        // 2. Owner sees it in /api/ask/assistants and /api/ask/personal-assistants
        assertThat(doGet("consumer", "/api/ask/assistants", 200))
                .anyMatch(a -> a.path("id").asLong() == pid && a.path("personal").asBoolean());
        assertThat(doGet("consumer", "/api/ask/personal-assistants", 200))
                .anyMatch(a -> a.path("id").asLong() == pid);

        // 3. Another user (creator) AND admin MUST NOT see it anywhere (Prompt Library, Ask list, personal list, or direct 404)
        assertThat(doGet("admin", "/api/prompts", 200).path("items"))
                .noneMatch(p -> p.path("id").asLong() == pid);
        assertThat(doGet("admin", "/api/ask/assistants", 200))
                .noneMatch(a -> a.path("id").asLong() == pid);
        assertThat(doGet("creator", "/api/ask/assistants", 200))
                .noneMatch(a -> a.path("id").asLong() == pid);
        assertThat(doGet("admin", "/api/ask/personal-assistants", 200))
                .noneMatch(a -> a.path("id").asLong() == pid);
        doGet("admin", "/api/prompts/" + pid, 404);
        doGet("creator", "/api/prompts/" + pid, 404);
        doPut("admin", "/api/ask/personal-assistants/" + pid, Map.of("name", "Hijack"), 404);
        doPost("admin", "/api/ask/conversations", Map.of(
                "promptId", pid, "modelIds", List.of(m1), "values", Map.of("question", "Hi")
        ), 404);

        // 4. Owner can start a chat, update it, and delete it cleanly
        JsonNode start = doPost("consumer", "/api/ask/conversations", Map.of(
                "promptId", pid, "modelIds", List.of(m1), "values", Map.of("question", "Hi")
        ), 200);
        long convId = start.path("conversation").path("id").asLong();
        assertThat(start.path("conversation").path("promptId").asLong()).isEqualTo(pid);

        JsonNode patched = doPatch("consumer", "/api/ask/conversations/" + convId,
                Map.of("title", "Pinned Python Study", "pinned", true), 200);
        assertThat(patched.path("title").asText()).isEqualTo("Pinned Python Study");
        assertThat(patched.path("pinned").asBoolean()).isTrue();
        doPatch("admin", "/api/ask/conversations/" + convId, Map.of("title", "Hack"), 404);

        JsonNode updated = doPut("consumer", "/api/ask/personal-assistants/" + pid, Map.of(
                "name", "My Renamed Coach",
                "systemInstructions", "Always answer in 2 short bullets."
        ), 200);
        assertThat(updated.path("name").asText()).isEqualTo("My Renamed Coach");

        doDelete("consumer", "/api/ask/personal-assistants/" + pid, 200);
        assertThat(doGet("consumer", "/api/ask/personal-assistants", 200))
                .noneMatch(a -> a.path("id").asLong() == pid);
    }
}
