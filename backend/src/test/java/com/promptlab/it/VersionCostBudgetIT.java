package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** Prompt version rollback, the cost estimate before a run, and monthly budgets. */
class VersionCostBudgetIT extends TestSupport {

    @Test
    void rollbackCopiesAnOldVersionIntoANewOneAndFollowsEditRules() throws Exception {
        long id = doPost("creator", "/api/prompts", Map.of("name", "Rollback me", "systemInstructions", "Be short.",
                "userTemplate", "Summarise {{text}}", "outputFormat", "TEXT"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + id, Map.of("userTemplate", "Summarise in 3 bullets: {{text}}", "changeNote", "bullets"), 200);

        JsonNode back = doPost("creator", "/api/prompts/" + id + "/versions/1/restore", Map.of("changeNote", "bullets were too long"), 200);
        assertThat(back.path("currentVersion").path("versionNumber").asInt()).isEqualTo(3);
        assertThat(back.path("currentVersion").path("userTemplate").asText()).isEqualTo("Summarise {{text}}");
        assertThat(back.path("currentVersion").path("changeNote").asText()).isEqualTo("Rolled back to v1: bullets were too long");
        // history is kept: v2 still exists unchanged
        assertThat(doGet("creator", "/api/prompts/" + id + "/versions/2", 200).path("userTemplate").asText()).contains("3 bullets");

        doPost("creator", "/api/prompts/" + id + "/versions/3/restore", null, 409);          // already current
        doPost("creator", "/api/prompts/" + id + "/versions/1/restore", null, 409);          // same content as current
        doPost("creator", "/api/prompts/" + id + "/versions/99/restore", null, 404);
        doPost("consumer", "/api/prompts/" + id + "/versions/2/restore", null, 404);       // consumers cannot see drafts
        doPost("analyst", "/api/prompts/" + id + "/versions/2/restore", null, 403);

        // a writer rolling back an approved prompt sends it back to draft, like any writer edit
        doPut("creator", "/api/prompts/" + id + "/status", Map.of("status", "APPROVED"), 200);
        doPost("consumer", "/api/prompts/" + id + "/versions/2/restore", null, 403);       // sees it, cannot edit
        JsonNode byWriter = doPost("writer", "/api/prompts/" + id + "/versions/2/restore", null, 200);
        assertThat(byWriter.path("status").asText()).isEqualTo("DRAFT");
        assertThat(byWriter.path("currentVersion").path("versionNumber").asInt()).isEqualTo(4);

        doPut("creator", "/api/prompts/" + id + "/status", Map.of("status", "ARCHIVED"), 200);
        doPost("creator", "/api/prompts/" + id + "/versions/1/restore", null, 403);   // only admins touch archived prompts
        doPost("admin", "/api/prompts/" + id + "/versions/1/restore", null, 409);     // and must restore it to draft first
    }

    @Test
    void estimateUsesPricesValidatesLikeARunAndSavesNothing() throws Exception {
        setMode("DEMO");
        long luna = modelId("gpt-6-luna");
        long sonnet = modelId("claude-sonnet-5-5");
        Map<String, Object> req = new HashMap<>(Map.of("userTemplate", "x".repeat(400), "modelIds", List.of(luna, sonnet)));

        JsonNode est = doPost("creator", "/api/experiments/estimate", req, 200);
        assertThat(est.path("demo").asBoolean()).isTrue();
        int inTokens = est.path("inputTokens").asInt();
        assertThat(inTokens).isEqualTo(57);
        JsonNode m0 = est.path("models").get(0);
        assertThat(m0.path("modelId").asLong()).isEqualTo(luna);
        assertThat(m0.path("expectedOutputTokens").asInt()).isEqualTo(400);
        assertThat(m0.path("outputBasis").asText()).isEqualTo("DEFAULT");
        // 57 input × $0.10/M + 400 output × $0.50/M = 0.0002057
        double m0Exp = 57 * 0.10e-6 + 400 * 0.50e-6;
        double m1Exp = 57 * 2.00e-6 + 400 * 10.00e-6;
        assertThat(m0.path("expectedCost").asDouble()).isCloseTo(m0Exp, within(1e-9));
        assertThat(m0.path("maxCost").asDouble()).isGreaterThan(m0.path("expectedCost").asDouble());
        assertThat(est.path("expectedTotal").asDouble()).isCloseTo(m0Exp + m1Exp, within(1e-9));
        assertThat(est.path("allPriced").asBoolean()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM experiments").query(Long.class).single()).isZero();

        // same validation as a real run
        doPost("analyst", "/api/experiments/estimate", req, 403);
        doPost("consumer", "/api/experiments/estimate", req, 403);   // ad-hoc prompts need an author role
        doPost("creator", "/api/experiments/estimate", Map.of("userTemplate", "hi", "modelIds", List.of()), 400);
        doPost("creator", "/api/experiments/estimate", Map.of("userTemplate", "hi", "modelIds", List.of(99999)), 404);

        // after a few runs the expected output comes from this model's history
        for (int i = 0; i < 3; i++) doPost("creator", "/api/experiments?wait=true", Map.of("userTemplate", "Hello " + i, "modelIds", List.of(luna)), 202);
        JsonNode again = doPost("creator", "/api/experiments/estimate", req, 200);
        assertThat(again.path("models").get(0).path("outputBasis").asText()).isEqualTo("HISTORY");
        assertThat(again.path("models").get(1).path("outputBasis").asText()).isEqualTo("DEFAULT");
    }

    @Test
    void budgetsTrackMonthlySpendWarnAndEnforceRoles() throws Exception {
        setMode("DEMO");
        long luna = modelId("gpt-6-luna");
        long creatorId = doGet("creator", "/api/auth/me", 200).path("id").asLong();

        doGet("analyst", "/api/budgets", 200);
        assertThat(doGet("creator", "/api/budgets", 403).path("message").asText()).contains("Admin or Analyst");
        doPost("analyst", "/api/budgets", Map.of("scope", "USER", "userId", creatorId, "monthlyLimitUsd", 1), 403);
        doPost("admin", "/api/budgets", Map.of("scope", "TEAM", "monthlyLimitUsd", 1), 400);
        doPost("admin", "/api/budgets", Map.of("scope", "USER", "userId", creatorId, "monthlyLimitUsd", 0), 400);
        doPost("admin", "/api/budgets", Map.of("scope", "USER", "userId", creatorId, "monthlyLimitUsd", 1, "warnPercent", 120), 400);
        doPost("admin", "/api/budgets", Map.of("scope", "USER", "monthlyLimitUsd", 1), 400);
        doPost("admin", "/api/budgets", Map.of("scope", "MODEL", "modelId", 99999, "monthlyLimitUsd", 1), 404);

        long userBudget = doPost("admin", "/api/budgets", Map.of("scope", "USER", "userId", creatorId,
                "monthlyLimitUsd", 1, "warnPercent", 80), 201).path("id").asLong();
        doPost("admin", "/api/budgets", Map.of("scope", "USER", "userId", creatorId, "monthlyLimitUsd", 2), 409);
        long modelBudget = doPost("admin", "/api/budgets", Map.of("scope", "MODEL", "modelId", luna,
                "monthlyLimitUsd", 1), 201).path("id").asLong();

        JsonNode fresh = doGet("admin", "/api/budgets", 200);
        assertThat(fresh.path("countsDemoSpend").asBoolean()).isTrue();
        assertThat(fresh.path("budgets")).hasSize(2);
        assertThat(fresh.path("budgets").get(0).path("state").asText()).isEqualTo("OK");

        doPost("creator", "/api/experiments?wait=true", Map.of("userTemplate", "Hello", "modelIds", List.of(luna)), 202);
        double spent = jdbc.sql("SELECT sum(total_cost) FROM cost_records").query(Double.class).single();
        assertThat(spent).isPositive();

        // tighten the limits so this month's spend crosses them: user budget over, model budget in the warning band
        doPut("admin", "/api/budgets/" + userBudget, Map.of("monthlyLimitUsd", spent / 2), 200);
        JsonNode warn = doPut("admin", "/api/budgets/" + modelBudget, Map.of("monthlyLimitUsd", spent * 1.1, "warnPercent", 50), 200);
        assertThat(warn.path("state").asText()).isEqualTo("WARNING");
        JsonNode list = doGet("analyst", "/api/budgets", 200).path("budgets");
        JsonNode user = list.get(0).path("scope").asText().equals("USER") ? list.get(0) : list.get(1);
        assertThat(user.path("state").asText()).isEqualTo("EXCEEDED");
        assertThat(user.path("spentUsd").asDouble()).isCloseTo(spent, within(1e-6));
        assertThat(user.path("percentUsed").asDouble()).isGreaterThanOrEqualTo(100);

        // the estimate before the next run shows both warnings; another user's run only sees the model budget
        JsonNode est = doPost("creator", "/api/experiments/estimate", Map.of("userTemplate", "Hello", "modelIds", List.of(luna)), 200);
        assertThat(est.path("budgetWarnings")).hasSize(2);
        JsonNode other = doPost("writer", "/api/experiments/estimate", Map.of("userTemplate", "Hello", "modelIds", List.of(luna)), 200);
        assertThat(other.path("budgetWarnings")).hasSize(1);
        assertThat(other.path("budgetWarnings").get(0).path("scope").asText()).isEqualTo("MODEL");

        // live mode counts only real spend, so the demo spend no longer counts
        setMode("LIVE");
        JsonNode live = doGet("admin", "/api/budgets", 200);
        assertThat(live.path("countsDemoSpend").asBoolean()).isFalse();
        assertThat(live.path("budgets").get(0).path("spentUsd").asDouble()).isZero();

        doDelete("analyst", "/api/budgets/" + userBudget, 403);
        doDelete("admin", "/api/budgets/" + userBudget, 204);
        doDelete("admin", "/api/budgets/" + userBudget, 404);
    }
}
