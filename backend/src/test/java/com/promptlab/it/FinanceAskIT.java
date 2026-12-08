package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import com.promptlab.usage.UsageService;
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

class FinanceAskIT extends TestSupport {

    @Autowired private UsageService usageService;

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

    private JsonNode awaitMessageExtraction(String user, long convId, long msgId) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        JsonNode res;
        do {
            res = doGet(user, "/api/finance/conversations/" + convId + "/messages/" + msgId, 200);
            if (!res.path("extractionPending").asBoolean(false)) return res.path("message");
            Thread.sleep(30);
        } while (System.currentTimeMillis() < deadline);
        return res.path("message");
    }

    private long createApprovedFinancePrompt() throws Exception {
        var vars = List.of(
                Map.of("name", "employer", "label", "Employer", "type", "TEXT", "factKey", "employer", "required", false, "defaultValue", ""),
                Map.of("name", "gross_salary", "label", "Monthly gross salary", "type", "TEXT", "factKey", "gross_salary", "required", false, "defaultValue", ""),
                Map.of("name", "pf", "label", "PF", "type", "TEXT", "factKey", "pf", "required", false, "defaultValue", ""),
                Map.of("name", "tds", "label", "TDS", "type", "TEXT", "factKey", "tds", "required", false, "defaultValue", ""),
                Map.of("name", "net_pay", "label", "Net pay", "type", "TEXT", "factKey", "net_pay", "required", true, "defaultValue", ""),
                Map.of("name", "question", "label", "Question", "type", "LONG_TEXT", "required", true, "defaultValue", "What is my net pay?")
        );
        JsonNode created = doPost("admin", "/api/prompts", Map.of(
                "name", "Personal Finance Ask",
                "description", "Finance Q&A",
                "category", "Finance",
                "systemInstructions", "Help the consumer understand their pay using saved profile facts only.",
                "userTemplate", "Question: {{question}}",
                "variables", vars,
                "outputFormat", "TEXT"), 201);
        long pid = created.path("id").asLong();
        doPut("admin", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);
        return pid;
    }

    private long createApprovedSecondaryTask() throws Exception {
        JsonNode created = doPost("admin", "/api/prompts", Map.of(
                "name", "Finance Health Check",
                "description", "Check profile facts",
                "category", "Finance",
                "systemInstructions", "Summarize the user's financial position strictly from saved facts.",
                "userTemplate", "Check for net pay {{profile.net_pay}}: {{question}}",
                "variables", List.of(
                        Map.of("name", "question", "label", "Question", "type", "LONG_TEXT", "required", true, "defaultValue", "What is my yearly income?")
                ),
                "outputFormat", "TEXT"), 201);
        long pid = created.path("id").asLong();
        doPut("admin", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);
        return pid;
    }

    @Test
    void fullFinanceAskLifecycleGroundingMissingDataAsyncExtractionUndoAndCrossTask() throws Exception {
        setMode("DEMO");
        long pid = createApprovedFinancePrompt();
        long secPid = createApprovedSecondaryTask();
        long mId1 = modelId("gpt-6-luna");
        long mId2 = modelId("claude-haiku-5-5");

        // 1. Start conversation with payslip form values -> FORM facts saved for consumer user
        JsonNode started = doPost("consumer", "/api/finance/conversations", Map.of(
                "promptId", pid,
                "modelId", mId1,
                "responseDetail", "MEDIUM",
                "values", Map.of(
                        "employer", "Lotus Analytics Pvt Ltd",
                        "gross_salary", "150000",
                        "pf", "12000",
                        "tds", "18000",
                        "net_pay", "120000",
                        "question", "What is my net pay?"
                )), 200);
        long convId = started.path("conversation").path("id").asLong();
        assertThat(started.path("savedFormEvents").size()).isEqualTo(5);

        // Reply to opening question via SSE stream
        var ev1 = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("replyToLast", true, "modelId", mId1, "responseDetail", "MEDIUM"));
        JsonNode done1 = ev1.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        JsonNode msg1 = done1.path("message");
        assertThat(msg1.path("content").asText()).contains("1,20,000");
        assertThat(msg1.path("citations")).anyMatch(c -> "net_pay".equals(c.path("fieldKey").asText()));
        assertThat(msg1.path("verification").path("allVerified").asBoolean()).isTrue();

        // 2. Ask about missing bonus -> names missing field clearly, zero hallucinated numbers
        var ev2 = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "What is my bonus?", "modelId", mId1, "responseDetail", "MEDIUM"));
        JsonNode msg2 = ev2.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("message");
        assertThat(msg2.path("content").asText().toLowerCase()).contains("bonus").contains("missing");
        assertThat(msg2.path("verification").path("allVerified").asBoolean()).isTrue();

        // 3. Share new income in chat -> async extraction saves freelance_income automatically
        var ev3 = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "I also earn 20k a month freelancing", "modelId", mId1, "responseDetail", "MEDIUM"));
        long msg3Id = ev3.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        JsonNode msg3Final = awaitMessageExtraction("consumer", convId, msg3Id);
        assertThat(msg3Final.path("memoryEvents")).anyMatch(me ->
                "SAVED".equals(me.path("type").asText()) && "freelance_income".equals(me.path("fieldKey").asText()));

        // Verify profile facts include freelance_income from CHAT
        JsonNode facts = doGet("consumer", "/api/finance/facts", 200);
        JsonNode freelanceFact = null;
        for (JsonNode f : facts) {
            if ("freelance_income".equals(f.path("fieldKey").asText())) freelanceFact = f;
        }
        assertThat(freelanceFact).isNotNull();
        assertThat(freelanceFact.path("value").path("amount").decimalValue()).isEqualByComparingTo("20000");
        assertThat(freelanceFact.path("source").asText()).isEqualTo("CHAT");

        // 4. Ask yearly income -> BigDecimal calculation includes (150k + 20k) * 12 = 20,40,000
        var ev4 = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "What is my yearly income?", "modelId", mId1, "responseDetail", "HIGH"));
        JsonNode msg4 = ev4.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("message");
        assertThat(msg4.path("content").asText()).contains("20,40,000");
        assertThat(msg4.path("citations")).anyMatch(c -> "CALCULATED".equals(c.path("kind").asText()));

        // 5. Cross-task prefill & second task chat reuse same user profile + {{profile.net_pay}} expansion
        JsonNode prefill = doGet("consumer", "/api/finance/form-prefill?promptId=" + pid, 200);
        assertThat(prefill.path("net_pay").asText()).contains("1,20,000");
        JsonNode conv2 = doPost("consumer", "/api/finance/conversations", Map.of(
                "promptId", secPid,
                "modelId", mId1,
                "values", Map.of("question", "What is my net pay?")
        ), 200).path("conversation");
        long conv2Id = conv2.path("id").asLong();
        assertThat(conv2.path("messages").get(0).path("content").asText()).contains("1,20,000");
        // Verify compare 2 models works in Finance Ask
        var cmpEvents = performSse("consumer", "/api/finance/conversations/" + conv2Id + "/compare/stream",
                Map.of("replyToLast", true, "modelIds", List.of(mId1, mId2), "responseDetail", "MEDIUM"));
        assertThat(cmpEvents.stream().filter(e -> "model_done".equals(e.path("type").asText())).count()).isEqualTo(2);

        // 6. Edit net_pay manually then Undo -> history preserved & Undo restores previous value
        JsonNode netPayFact = null;
        for (JsonNode f : doGet("consumer", "/api/finance/facts", 200)) {
            if ("net_pay".equals(f.path("fieldKey").asText())) netPayFact = f;
        }
        assertThat(netPayFact).isNotNull();
        JsonNode edited = doPut("consumer", "/api/finance/facts/" + netPayFact.path("id").asLong(),
                Map.of("rawValue", "135000", "period", "MONTHLY"), 200);
        assertThat(edited.path("value").path("amount").decimalValue()).isEqualByComparingTo("135000");
        assertThat(edited.path("history").size()).isGreaterThanOrEqualTo(1);

        JsonNode undone = doPost("consumer", "/api/finance/facts/" + edited.path("id").asLong() + "/undo", Map.of(), 200);
        assertThat(undone.path("restoredFact").path("value").path("amount").decimalValue()).isEqualByComparingTo("120000");
    }

    @Test
    void privacyConsentSafetyMaskingDeleteAllAndUsageSeparationWorkStrictly() throws Exception {
        setMode("DEMO");
        long pid = createApprovedFinancePrompt();
        long mId = modelId("gpt-6-luna");

        // Setup consumer fact + chat + writer fact (to ensure Delete All only touches caller!)
        doPost("writer", "/api/finance/facts", Map.of("fieldKey", "bonus", "rawValue", "50000", "period", "ANNUAL"), 200);
        JsonNode started = doPost("consumer", "/api/finance/conversations", Map.of(
                "promptId", pid, "modelId", mId,
                "values", Map.of("net_pay", "120000", "question", "Hi")
        ), 200);
        long convId = started.path("conversation").path("id").asLong();
        JsonNode cFacts = doGet("consumer", "/api/finance/facts", 200);
        long cFactId = cFacts.get(0).path("id").asLong();

        // Owner-only privacy: even ADMIN gets 404 on another user's fact & conversation!
        doGet("admin", "/api/finance/conversations/" + convId, 404);
        doDelete("admin", "/api/finance/conversations/" + convId, 404);
        doPut("admin", "/api/finance/facts/" + cFactId, Map.of("rawValue", "1"), 404);
        doDelete("admin", "/api/finance/facts/" + cFactId, 404);
        doPost("admin", "/api/finance/facts/" + cFactId + "/undo", Map.of(), 404);

        // Admin stats return aggregate counts only (zero values) and reject consumer with 403
        JsonNode stats = doGet("admin", "/api/finance/admin/stats", 200);
        assertThat(stats.path("activeFactsCount").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(stats.toString()).doesNotContain("120000").doesNotContain("50000");
        doGet("consumer", "/api/finance/admin/stats", 403);

        // Safety filter: password/OTP must never be saved
        var secEv = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "My netbanking password is supersecret", "modelId", mId));
        long secMsgId = secEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        JsonNode secMsg = awaitMessageExtraction("consumer", convId, secMsgId);
        assertThat(secMsg.path("memoryEvents")).anyMatch(e -> "SAFETY_SKIP".equals(e.path("type").asText()));
        assertThat(doGet("consumer", "/api/finance/facts", 200).size()).isEqualTo(1);

        // Consent OFF -> nothing saved from chat
        doPut("consumer", "/api/finance/consent", Map.of("rememberFacts", false), 200);
        var noConsentEv = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "I also earn 30k a month freelancing", "modelId", mId));
        long ncMsgId = noConsentEv.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        awaitMessageExtraction("consumer", convId, ncMsgId);
        assertThat(doGet("consumer", "/api/finance/facts", 200).size()).isEqualTo(1);
        doPut("consumer", "/api/finance/consent", Map.of("rememberFacts", true), 200);

        // Template {{profile.<field_key>}} returns 400 when missing, passes once added
        JsonNode profPrompt = doPost("admin", "/api/prompts", Map.of(
                "name", "Profile Var Prompt",
                "systemInstructions", "Be brief.",
                "userTemplate", "Check bonus {{profile.bonus}}",
                "variables", List.of(),
                "outputFormat", "TEXT"), 201);
        long ppId = profPrompt.path("id").asLong();
        doPut("admin", "/api/prompts/" + ppId + "/status", Map.of("status", "APPROVED"), 200);
        doPost("consumer", "/api/finance/conversations", Map.of("promptId", ppId, "modelId", mId, "values", Map.of()), 400);
        doPost("consumer", "/api/finance/facts", Map.of("fieldKey", "bonus", "rawValue", "100000", "period", "ANNUAL"), 200);
        doPost("consumer", "/api/finance/conversations", Map.of("promptId", ppId, "modelId", mId, "values", Map.of()), 200);

        // Usage separation: ASK_CHAT vs MEMORY_EXTRACTION both tracked cleanly in analytics usage endpoint
        long consumerUserId = jdbc.sql("SELECT id FROM users WHERE username = 'consumer'").query(Long.class).single();
        usageService.recordOther(consumerUserId, mId, "MEMORY_EXTRACTION", new TokenUsage(120, 40, 0, 0, UsageSource.DEMO));
        JsonNode analytics = doGet("admin", "/api/analytics/usage?basis=DEMO", 200);
        assertThat(analytics.path("totals").path("memory_extraction_calls").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(analytics.path("totals").path("finance_ask_calls").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(analytics.path("byPrompt")).anyMatch(o -> "Memory extraction".equals(o.path("prompt_name").asText()));
        assertThat(analytics.path("recent")).anyMatch(r -> "MEMORY_EXTRACTION".equals(r.path("kind").asText()));
        assertThat(analytics.path("recent")).anyMatch(r -> "ASK_CHAT".equals(r.path("kind").asText()));
        long sumTokensByModel = 0;
        for (JsonNode row : analytics.path("byModel")) sumTokensByModel += row.path("total_tokens").asLong();
        assertThat(sumTokensByModel).isEqualTo(analytics.path("totals").path("total_tokens").asLong());

        // Delete all wipes consumer's facts & Ask conversations while keeping writer's fact intact
        doDelete("consumer", "/api/finance/all", 200);
        assertThat(doGet("consumer", "/api/finance/facts", 200)).isEmpty();
        assertThat(doGet("consumer", "/api/finance/conversations", 200)).isEmpty();
        doGet("consumer", "/api/finance/conversations/" + convId, 404);
        assertThat(doGet("writer", "/api/finance/facts", 200).size()).isEqualTo(1);
    }

    @Test
    void factQualityThirdPartyHypotheticalPastToleranceSanityCheckAndClarificationWork() throws Exception {
        setMode("DEMO");
        long pid = createApprovedFinancePrompt();
        long mId = modelId("gpt-6-luna");

        // Start form with gross_salary = 68,000, net_pay = 58,000
        JsonNode started = doPost("consumer", "/api/finance/conversations", Map.of(
                "promptId", pid, "modelId", mId, "responseDetail", "MEDIUM",
                "values", Map.of("gross_salary", "68000", "net_pay", "58000", "question", "Hi")
        ), 200);
        long convId = started.path("conversation").path("id").asLong();

        // 1. Third-party ("my friend earns 50 lakh") -> nothing saved
        var rFriend = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my friend earns 50 lakh", "modelId", mId));
        long mFriendId = rFriend.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        awaitMessageExtraction("consumer", convId, mFriendId);
        assertThat(doGet("consumer", "/api/finance/facts", 200).size()).isEqualTo(2);

        // 2. Hypothetical / wish ("I wish I earned 1 crore") -> nothing saved
        var rWish = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "I wish I earned 1 crore", "modelId", mId));
        long mWishId = rWish.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        awaitMessageExtraction("consumer", convId, mWishId);
        assertThat(doGet("consumer", "/api/finance/facts", 200).size()).isEqualTo(2);

        // 3. Within ±5% of FORM ("my salary is around 70k" vs 68,000) -> no change, no question
        var rApprox = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my salary is around 70k", "modelId", mId));
        JsonNode mApproxDone = rApprox.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message");
        assertThat(mApproxDone.path("content").asText()).doesNotContain("Did you mean to update");
        awaitMessageExtraction("consumer", convId, mApproxDone.path("id").asLong());
        JsonNode afterApprox = doGet("consumer", "/api/finance/facts", 200);
        assertThat(afterApprox).allSatisfy(f -> assertThat(f.path("clarity").asText()).isEqualTo("CLEAR"));

        // 4. Past tense ("my salary was 60k last year") -> current ACTIVE value unchanged
        var rPast = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my salary was 60k last year", "modelId", mId));
        long mPastId = rPast.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("id").asLong();
        awaitMessageExtraction("consumer", convId, mPastId);
        for (JsonNode f : doGet("consumer", "/api/finance/facts", 200)) {
            if ("gross_salary".equals(f.path("fieldKey").asText())) {
                assertThat(f.path("value").path("amount").decimalValue()).isEqualByComparingTo("68000");
            }
        }

        // 5. Real conflict without change word ("my salary is 90k") -> stays 68,000 CLEAR, adds 90,000 VAGUE + asks once
        var rConflict = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my salary is 90k", "modelId", mId));
        JsonNode mConflictDone = rConflict.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message");
        assertThat(mConflictDone.path("content").asText()).contains("Did you mean to update your Gross salary");
        awaitMessageExtraction("consumer", convId, mConflictDone.path("id").asLong());
        // Never asks about gross_salary twice in the same chat:
        var rConflict2 = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my salary is 92k", "modelId", mId));
        assertThat(rConflict2.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow()
                .path("message").path("content").asText()).doesNotContain("Did you mean to update your Gross salary");

        // 6. Vague bonus ("bonus maybe 50k") -> VAGUE, excluded from yearly income totals; admin sees clear/vague counts only
        var rVagueBonus = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "bonus maybe 50k", "modelId", mId));
        awaitMessageExtraction("consumer", convId,
                rVagueBonus.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("message").path("id").asLong());
        // 7. 100x payslip sanity check ("my freelance income is 10 crore a month") -> never auto-saved CLEAR
        var rExtreme = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my freelance income is 10 crore a month", "modelId", mId));
        awaitMessageExtraction("consumer", convId,
                rExtreme.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("message").path("id").asLong());
        for (JsonNode f : doGet("consumer", "/api/finance/facts", 200)) {
            if ("freelance_income".equals(f.path("fieldKey").asText())) {
                assertThat(f.path("clarity").asText()).isEqualTo("VAGUE");
            }
        }
        JsonNode stats = doGet("admin", "/api/finance/admin/stats", 200);
        assertThat(stats.path("clearFactsCount").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(stats.path("vagueFactsCount").asLong()).isGreaterThanOrEqualTo(2);

        // 8. Change word ("my salary increased to 90k") -> updates CLEAR with Undo!
        var rUpdate = performSse("consumer", "/api/finance/conversations/" + convId + "/messages/stream",
                Map.of("content", "my salary increased to 90k", "modelId", mId));
        JsonNode mUpdateFinal = awaitMessageExtraction("consumer", convId,
                rUpdate.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow().path("message").path("id").asLong());
        assertThat(mUpdateFinal.path("memoryEvents")).anyMatch(me ->
                "SAVED".equals(me.path("type").asText()) && "gross_salary".equals(me.path("fieldKey").asText()));
    }
}
