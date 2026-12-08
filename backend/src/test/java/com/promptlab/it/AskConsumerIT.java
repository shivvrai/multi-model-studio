package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class AskConsumerIT extends TestSupport {
    private static final String SYS_SECRET = "SECRET_SYS_INSTRUCTIONS_ONLY_AUTHORS_9981";
    private static final String TPL_SECRET = "SECRET_USER_TEMPLATE_MUST_STAY_HIDDEN_4412 {{customer_name}} tier={{tier}}";

    @Test
    void consumerNeverReceivesSystemPromptOrTemplateAcrossAnyEndpoint() throws Exception {
        long draftId = doPost("creator", "/api/prompts", Map.of(
                "name", "Hidden Draft",
                "category", "Internal",
                "systemInstructions", "DRAFT_SECRET_SYS",
                "userTemplate", "DRAFT_SECRET_TPL {{q}}"), 201).path("id").asLong();

        long approvedId = doPost("creator", "/api/prompts", Map.of(
                "name", "Customer Intake",
                "description", "Friendly intake helper",
                "category", "Banking",
                "systemInstructions", SYS_SECRET,
                "userTemplate", TPL_SECRET,
                "variables", List.of(
                        Map.of("name", "customer_name", "label", "Full name", "type", "TEXT",
                                "description", "Customer legal name", "required", true),
                        Map.of("name", "tier", "label", "Account tier", "type", "SELECT",
                                "options", List.of("Gold", "Silver"), "required", true)),
                "outputFormat", "TEXT"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + approvedId + "/status", Map.of("status", "APPROVED"), 200);

        // Prompt endpoints for CONSUMER
        MvcResult listRes = call("consumer", get("/api/prompts"), null, 200);
        String listBody = listRes.getResponse().getContentAsString();
        assertThat(listBody).doesNotContain(SYS_SECRET, TPL_SECRET, "DRAFT_SECRET", "systemInstructions", "userTemplate");
        assertThat(mapper.readTree(listBody).path("total").asInt()).isEqualTo(1);

        MvcResult detailRes = call("consumer", get("/api/prompts/" + approvedId), null, 200);
        String detailBody = detailRes.getResponse().getContentAsString();
        assertThat(detailBody).contains("Customer Intake", "Banking", "Full name");
        assertThat(detailBody).doesNotContain(SYS_SECRET, TPL_SECRET, "systemInstructions", "userTemplate");

        MvcResult askListRes = call("consumer", get("/api/ask/prompts"), null, 200);
        String askListBody = askListRes.getResponse().getContentAsString();
        assertThat(askListBody).contains("Customer Intake", "Banking");
        assertThat(askListBody).doesNotContain(SYS_SECRET, TPL_SECRET, "DRAFT_SECRET", "systemInstructions", "userTemplate");

        // Forbidden internal prompt inspection endpoints for CONSUMER
        doGet("consumer", "/api/prompts/" + draftId, 404);
        doGet("consumer", "/api/prompts/" + approvedId + "/versions", 403);
        doGet("consumer", "/api/prompts/" + approvedId + "/versions/1", 403);
        doPost("consumer", "/api/prompts/" + approvedId + "/resolve",
                Map.of("values", Map.of("customer_name", "Meera", "tier", "Gold")), 403);

        // Experiment endpoints for CONSUMER
        long luna = modelId("gpt-6-luna");
        MvcResult createRes = call("consumer", post("/api/experiments?wait=true"),
                Map.of("promptId", approvedId,
                        "values", Map.of("customer_name", "Meera Iyer", "tier", "Gold"),
                        "modelIds", List.of(luna)),
                202);
        String createBody = createRes.getResponse().getContentAsString();
        assertThat(createBody).doesNotContain(SYS_SECRET, TPL_SECRET, "systemSnapshot", "templateSnapshot", "resolvedPrompt");
        JsonNode created = mapper.readTree(createBody);
        long expId = created.path("id").asLong();
        long runId = created.path("runs").get(0).path("id").asLong();

        for (String path : List.of(
                "/api/experiments/" + expId,
                "/api/ask/experiments/" + expId,
                "/api/experiments",
                "/api/runs/" + runId)) {
            String body = call("consumer", get(path), null, 200).getResponse().getContentAsString();
            assertThat(body).as("GET " + path)
                    .doesNotContain(SYS_SECRET, TPL_SECRET, "systemSnapshot", "templateSnapshot", "resolvedPrompt");
        }

        // SSE stream must also omit snapshots/resolvedPrompt for CONSUMER
        MvcResult asyncStream = mvc.perform(post("/api/experiments/stream")
                        .with(httpBasic("consumer", PW))
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of(
                                "promptId", approvedId,
                                "values", Map.of("customer_name", "Stream User", "tier", "Silver"),
                                "modelIds", List.of(luna)))))
                .andReturn();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(asyncStream))
                .andExpect(r -> {
                    assertThat(r.getResponse().getStatus()).isEqualTo(200);
                    assertThat(r.getResponse().getContentAsString())
                            .doesNotContain(SYS_SECRET, TPL_SECRET, "systemSnapshot", "templateSnapshot", "resolvedPrompt");
                });
    }

    @Test
    void consumerCanOnlyRunApprovedCurrentVersions() throws Exception {
        long luna = modelId("gpt-6-luna");
        long pid = doPost("creator", "/api/prompts", Map.of(
                "name", "Versioned Prompt",
                "systemInstructions", "v1",
                "userTemplate", "Hello {{name}}"), 201).path("id").asLong();

        // Draft: Consumer cannot see or run
        doPost("consumer", "/api/experiments",
                Map.of("promptId", pid, "values", Map.of("name", "Asha"), "modelIds", List.of(luna)), 404);

        // Approve v1 -> Consumer can run
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);
        doPost("consumer", "/api/experiments?wait=true",
                Map.of("promptId", pid, "values", Map.of("name", "Asha"), "modelIds", List.of(luna)), 202);

        // Creator adds v2 while APPROVED -> v1 blocked for Consumer, v2 allowed
        doPut("creator", "/api/prompts/" + pid, Map.of("userTemplate", "Hello v2 {{name}}"), 200);
        doPost("consumer", "/api/experiments",
                Map.of("promptId", pid, "versionNumber", 1, "values", Map.of("name", "Asha"), "modelIds", List.of(luna)), 403);
        doPost("consumer", "/api/experiments?wait=true",
                Map.of("promptId", pid, "values", Map.of("name", "Asha"), "modelIds", List.of(luna)), 202);

        // Admin & Creator can also preview /api/ask/prompts (only APPROVED visible)
        assertThat(doGet("admin", "/api/ask/prompts", 200).size()).isEqualTo(1);
        assertThat(doGet("creator", "/api/ask/prompts", 200).size()).isEqualTo(1);
        doGet("writer", "/api/ask/prompts", 403);

        // Archived -> blocked
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "ARCHIVED"), 200);
        doPost("consumer", "/api/experiments",
                Map.of("promptId", pid, "values", Map.of("name", "Asha"), "modelIds", List.of(luna)), 404);
    }

    @Test
    void validatesRequiredFieldsAndDeclaredInputTypesOnServer() throws Exception {
        long luna = modelId("gpt-6-luna");

        // Invalid dropdown definition (no options) is rejected
        doPost("creator", "/api/prompts", Map.of(
                "name", "Bad Select",
                "userTemplate", "Pick {{tier}}",
                "variables", List.of(Map.of("name", "tier", "type", "SELECT", "required", true))), 400);

        long pid = doPost("creator", "/api/prompts", Map.of(
                "name", "Loan Check",
                "category", "Banking",
                "userTemplate", "Amount {{amount}}, Tier {{tier}}, Date {{due_date}}, Express {{express}}, Note {{note}}",
                "variables", List.of(
                        Map.of("name", "amount", "label", "Loan amount", "type", "NUMBER", "required", true),
                        Map.of("name", "tier", "label", "Tier", "type", "SELECT", "options", List.of("Gold", "Silver"), "required", true),
                        Map.of("name", "due_date", "label", "Start date", "type", "DATE", "required", true),
                        Map.of("name", "express", "label", "Express review", "type", "BOOLEAN", "required", true),
                        Map.of("name", "note", "label", "Notes", "type", "LONG_TEXT", "required", false))), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);

        // Missing required fields
        JsonNode missing = doPost("consumer", "/api/experiments",
                Map.of("promptId", pid, "values", Map.of("amount", "5000"), "modelIds", List.of(luna)), 400);
        assertThat(missing.path("code").asText()).isEqualTo("MISSING_VARIABLES");

        // Invalid NUMBER
        JsonNode badNum = doPost("consumer", "/api/experiments", Map.of(
                "promptId", pid,
                "values", Map.of("amount", "abc", "tier", "Gold", "due_date", "2026-12-08", "express", "Yes"),
                "modelIds", List.of(luna)), 400);
        assertThat(badNum.path("code").asText()).isEqualTo("INVALID_VARIABLE_VALUES");

        // Invalid SELECT option
        doPost("consumer", "/api/experiments", Map.of(
                "promptId", pid,
                "values", Map.of("amount", "5000", "tier", "Bronze", "due_date", "2026-12-08", "express", "Yes"),
                "modelIds", List.of(luna)), 400);

        // Invalid DATE
        doPost("consumer", "/api/experiments", Map.of(
                "promptId", pid,
                "values", Map.of("amount", "5000", "tier", "Gold", "due_date", "12/08/2026", "express", "Yes"),
                "modelIds", List.of(luna)), 400);

        // Invalid BOOLEAN
        doPost("consumer", "/api/experiments", Map.of(
                "promptId", pid,
                "values", Map.of("amount", "5000", "tier", "Gold", "due_date", "2026-12-08", "express", "maybe"),
                "modelIds", List.of(luna)), 400);

        // Valid inputs succeed
        doPost("consumer", "/api/experiments?wait=true", Map.of(
                "promptId", pid,
                "values", Map.of("amount", "5000", "tier", "Gold", "due_date", "2026-12-08", "express", "Yes", "note", ""),
                "modelIds", List.of(luna)), 202);
    }

    @Test
    void sortsAskAnswersByConfidenceAndStreamsRunFeedbackIntoImprovementsAndSpend() throws Exception {
        long luna = modelId("gpt-6-luna");
        long nano = modelId("gpt-5-nano");
        long haiku = modelId("claude-haiku-5-5");
        long sonnet = modelId("claude-sonnet-5-5");

        long consumerId = jdbc.sql("SELECT id FROM users WHERE username = 'consumer'").query(Long.class).single();
        doPost("admin", "/api/budgets", Map.of(
                "scope", "USER", "userId", consumerId, "monthlyLimitUsd", 2.0, "warnPercent", 80), 201);

        JsonNode beforeSpend = doGet("consumer", "/api/ask/spend", 200);
        assertThat(beforeSpend.path("budgetLimitUsd").asDouble()).isEqualTo(2.0);
        assertThat(beforeSpend.path("totalTokens").asLong()).isZero();

        long pid = doPost("creator", "/api/prompts", Map.of(
                "name", "Confidence Triage",
                "category", "Support",
                "systemInstructions", "Classify ticket and return confidence",
                "userTemplate", "Ticket: {{ticket}}"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);

        JsonNode exp = doPost("consumer", "/api/experiments?wait=true", Map.of(
                "promptId", pid,
                "values", Map.of("ticket", "Duplicate billing charge"),
                "modelIds", List.of(luna, nano, haiku, sonnet)), 202);
        long expId = exp.path("id").asLong();
        JsonNode rawRuns = exp.path("runs");
        assertThat(rawRuns.size()).isEqualTo(4);

        long r0 = rawRuns.get(0).path("id").asLong();
        long r1 = rawRuns.get(1).path("id").asLong();
        long r2 = rawRuns.get(2).path("id").asLong();
        long r3 = rawRuns.get(3).path("id").asLong();

        // Force distinct confidence / no-confidence / failed states to verify confidence-first Ask sorting
        jdbc.sql("UPDATE execution_runs SET status = 'SUCCEEDED', response_text = '{\"confidence\": 0.62, \"summary\": \"Low\"}', completed_at = now() - interval '30 seconds' WHERE id = ?").param(r0).update();
        jdbc.sql("UPDATE execution_runs SET status = 'SUCCEEDED', response_text = '{\"confidence\": 0.94, \"summary\": \"High\"}', completed_at = now() - interval '10 seconds' WHERE id = ?").param(r1).update();
        jdbc.sql("UPDATE execution_runs SET status = 'SUCCEEDED', response_text = 'Plain text without confidence', completed_at = now() - interval '20 seconds' WHERE id = ?").param(r2).update();
        jdbc.sql("UPDATE execution_runs SET status = 'FAILED', response_text = NULL, error_type = 'RATE_LIMIT', error_message = 'Busy', completed_at = now() - interval '40 seconds' WHERE id = ?").param(r3).update();

        JsonNode askExp = doGet("consumer", "/api/ask/experiments/" + expId, 200);
        JsonNode sorted = askExp.path("runs");
        assertThat(sorted.get(0).path("id").asLong()).isEqualTo(r1); // 0.94 first
        assertThat(sorted.get(0).path("confidence").asDouble()).isEqualTo(0.94);
        assertThat(sorted.get(1).path("id").asLong()).isEqualTo(r0); // 0.62 second
        assertThat(sorted.get(2).path("id").asLong()).isEqualTo(r2); // no confidence third
        assertThat(sorted.get(3).path("id").asLong()).isEqualTo(r3); // FAILED last

        // Spend panel updated after the run
        JsonNode afterSpend = doGet("consumer", "/api/ask/spend", 200);
        assertThat(afterSpend.path("totalTokens").asLong()).isPositive();
        assertThat(afterSpend.path("spentUsd").asDouble()).isPositive();
        assertThat(afterSpend.path("percentLeft").asDouble()).isLessThanOrEqualTo(100.0);

        // Consumer thumbs-down + comment flows into Improvements for Admin/Creator
        doPut("consumer", "/api/runs/" + r0 + "/rating",
                Map.of("rating", -1, "comment", "Confidence score should explain duplicate charge"), 200);

        JsonNode improvements = doGet("admin", "/api/improvements", 200);
        JsonNode items = improvements.path("groups").get(0).path("items");
        assertThat(items.size()).isEqualTo(1);
        long feedbackId = items.get(0).path("id").asLong();
        assertThat(items.get(0).path("comment").asText()).contains("duplicate charge");
        assertThat(items.get(0).path("question").asText()).contains("Duplicate billing charge").doesNotContain("{{ticket}}");

        // Addressing the Ask feedback creates a DRAFT version and marks feedback addressed
        JsonNode improved = doPut("admin", "/api/prompts/" + pid, Map.of(
                "systemInstructions", "Classify ticket, explain billing evidence, return confidence",
                "userTemplate", "Ticket: {{ticket}}",
                "forceDraft", true,
                "addressedFeedbackIds", List.of(feedbackId)), 200);
        assertThat(improved.path("status").asText()).isEqualTo("DRAFT");

        JsonNode afterAddr = doGet("admin", "/api/improvements?onlyUnaddressed=true", 200);
        assertThat(afterAddr.path("groups").size()).isZero();
    }
}
