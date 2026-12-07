package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.evals.EvalService;
import com.promptlab.seed.DemoDataSeeder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** LLM evals end to end in DEMO mode: suites, cases, graded runs, the LLM judge's usage, history/analytics split and roles. */
class EvalIT extends TestSupport {

    @Autowired EvalService evalService;

    long prompt() throws Exception {
        return doPost("creator", "/api/prompts", Map.of("name", "Payslip extraction", "userTemplate", "Extract the payslip:\n{{doc}}",
                "outputFormat", "JSON", "outputSchema", mapper.readTree(SCHEMA)), 201).path("id").asLong();
    }

    static Map<String, Object> testCase(String name, String doc, String expectedName) {
        return Map.of("name", name, "variableValues", Map.of("doc", doc),
                "expectedOutput", "{\"employee_name\": \"" + expectedName + "\", \"gross_salary\": 1850000}",
                "checks", List.of(Map.of("type", "schema_valid"),
                        Map.of("type", "field_equals", "path", "employee_name", "value", expectedName),
                        Map.of("type", "field_in_range", "path", "gross_salary", "min", 0),
                        Map.of("type", "llm_judge", "criteria", "The employee name and gross salary match the payslip")));
    }

    long suite(long promptId) throws Exception {
        String other = DemoDataSeeder.SAMPLE_PAYSLIP.replace("Meera Iyer", "Tara Joshi");
        JsonNode s = doPost("creator", "/api/evals/suites", Map.of("promptId", promptId, "name", "Payslip names",
                "cases", List.of(testCase("Meera", DemoDataSeeder.SAMPLE_PAYSLIP, "Meera Iyer"), testCase("Tara", other, "Tara Joshi"))), 201);
        assertThat(s.path("cases")).hasSize(2);
        assertThat(s.path("canRun").asBoolean()).isTrue();
        return s.path("suite").path("id").asLong();
    }

    Map<String, Object> runBody(boolean judge) {
        Map<String, Object> b = new HashMap<>();
        b.put("modelIds", List.of(modelId("gpt-6-luna"), modelId("claude-haiku-5-5")));
        if (judge) b.put("judgeModelId", modelId("gpt-5-nano"));
        return b;
    }

    @Test
    void runGradesEveryCaseOnEveryModelAndRecordsJudgeUsage() throws Exception {
        setMode("DEMO");
        long suiteId = suite(prompt());
        JsonNode run = doPost("writer", "/api/evals/suites/" + suiteId + "/runs?wait=true", runBody(true), 202);

        assertThat(run.path("run").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(run.path("run").path("executionMode").asText()).isEqualTo("DEMO");
        assertThat(run.path("run").path("judgePromptVersion").asText()).isEqualTo(EvalService.JUDGE_PROMPT_VERSION);
        assertThat(run.path("run").path("resultsDone").asInt()).isEqualTo(4);
        assertThat(run.path("run").path("resultsExpected").asInt()).isEqualTo(4);
        assertThat(run.path("leaderboard")).hasSize(2);
        assertThat(run.path("leaderboard").get(0).path("rank").asInt()).isEqualTo(1);
        for (JsonNode m : run.path("leaderboard")) {
            assertThat(m.path("cases").asInt()).isEqualTo(2);
            assertThat(m.path("totalTokens").asLong()).isPositive();
            assertThat(m.path("failedCalls").asInt()).isZero();
        }
        assertThat(run.path("cases")).hasSize(2);
        for (JsonNode row : run.path("cases")) {
            assertThat(row.path("results")).hasSize(2);
            for (JsonNode cell : row.path("results")) {
                assertThat(cell.path("runStatus").asText()).isEqualTo("SUCCEEDED");
                JsonNode checks = cell.path("checks");
                assertThat(checks).hasSize(4);
                // the demo model copies "Employee Name: ..." from the payslip, so the rule checks pass
                assertThat(checks.get(0).path("status").asText()).isEqualTo("PASS");
                assertThat(checks.get(1).path("status").asText()).isEqualTo("PASS");
                assertThat(checks.get(2).path("status").asText()).isEqualTo("PASS");
                // the judge ran (simulated in DEMO mode) and says so
                assertThat(checks.get(3).path("status").asText()).isIn("PASS", "FAIL");
                assertThat(cell.path("judgeScore").asInt()).isBetween(1, 5);
                assertThat(cell.path("judgeReason").asText()).contains("Simulated");
                assertThat(cell.path("output").asText()).contains("employee_name");
            }
        }
        // 2 cases x 2 models x 1 judge check
        assertThat(run.path("judgeUsage").path("calls").asInt()).isEqualTo(4);
        assertThat(run.path("judgeUsage").path("totalTokens").asLong()).isPositive();

        // eval experiments stay out of the playground history unless asked for; analytics counts them separately
        assertThat(doGet("writer", "/api/experiments", 200).path("total").asInt()).isZero();
        assertThat(doGet("writer", "/api/experiments?includeEvals=true", 200).path("total").asInt()).isEqualTo(2);
        JsonNode totals = doGet("analyst", "/api/analytics/usage", 200).path("totals");
        assertThat(totals.path("eval_runs").asInt()).isEqualTo(4);
        assertThat(totals.path("judge_calls").asInt()).isEqualTo(4);
        assertThat(totals.path("playground_runs").asInt()).isZero();
        assertThat(totals.path("executions").asInt()).isEqualTo(8);

        // the suite shows its last run
        JsonNode detail = doGet("analyst", "/api/evals/suites/" + suiteId, 200);
        assertThat(detail.path("runs")).hasSize(1);
        assertThat(detail.path("suite").path("lastRun").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(detail.path("canManage").asBoolean()).isFalse();
    }

    @Test
    void withoutAJudgeJudgeChecksAreSkippedAndFailedCallsFailTheCase() throws Exception {
        setMode("DEMO");
        long pid = prompt();
        JsonNode s = doPost("creator", "/api/evals/suites", Map.of("promptId", pid, "name", "Flaky provider",
                "cases", List.of(testCase("Anthropic fails", DemoDataSeeder.SAMPLE_PAYSLIP + "\n[[demo:fail:anthropic]]", "Meera Iyer"))), 201);
        JsonNode run = doPost("creator", "/api/evals/suites/" + s.path("suite").path("id").asLong() + "/runs?wait=true", runBody(false), 202);
        assertThat(run.path("run").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(run.path("judgeUsage").path("calls").asInt()).isZero();
        for (JsonNode cell : run.path("cases").get(0).path("results")) {
            boolean anthropic = cell.path("modelId").asLong() == modelId("claude-haiku-5-5");
            if (anthropic) {
                assertThat(cell.path("passed").asBoolean()).isFalse();
                assertThat(cell.path("score").asDouble()).isZero();
                assertThat(cell.path("runStatus").asText()).isEqualTo("FAILED");
            } else {
                assertThat(cell.path("passed").asBoolean()).isTrue();
                assertThat(cell.path("checks").get(3).path("status").asText()).isEqualTo("SKIPPED");
            }
        }
        JsonNode board = run.path("leaderboard");
        assertThat(board.get(0).path("modelIdentifier").asText()).isEqualTo("gpt-6-luna");
        assertThat(board.get(0).path("passRate").asDouble()).isEqualTo(1.0);
        assertThat(board.get(1).path("failedCalls").asInt()).isEqualTo(1);
    }

    @Test
    void casesAreValidatedAndSuitesCanBeEditedAndArchived() throws Exception {
        setMode("DEMO");
        long pid = prompt();
        long suiteId = suite(pid);
        // unknown variable and a broken check are rejected with every problem listed
        JsonNode err = doPost("creator", "/api/evals/suites/" + suiteId + "/cases", Map.of("name", "bad",
                "variableValues", Map.of("nope", "x"), "checks", List.of(Map.of("type", "regex", "pattern", "(["))), 400);
        assertThat(err.toString()).contains("INVALID_TEST_CASE", "no variable named 'nope'", "invalid pattern");
        // a case missing a required value is caught when the run starts
        JsonNode added = doPost("writer", "/api/evals/suites/" + suiteId + "/cases", Map.of("name", "empty", "variableValues", Map.of()), 201);
        assertThat(doPost("creator", "/api/evals/suites/" + suiteId + "/runs", runBody(false), 400).toString()).contains("empty", "doc");
        doPut("writer", "/api/evals/cases/" + added.path("id").asLong(), Map.of("variableValues", Map.of("doc", "Employee Name: Asha Rao")), 200);
        doDelete("writer", "/api/evals/cases/" + added.path("id").asLong(), 204);
        // names are unique per prompt
        doPost("creator", "/api/evals/suites", Map.of("promptId", pid, "name", "payslip NAMES"), 409);
        doPatch("writer", "/api/evals/suites/" + suiteId, Map.of("description", "Two fictional payslips"), 200);

        doPost("creator", "/api/evals/suites/" + suiteId + "/runs?wait=true", runBody(true), 202);
        long usageBefore = jdbc.sql("SELECT count(*) FROM usage_records").query(Long.class).single();
        doDelete("writer", "/api/evals/suites/" + suiteId, 403);   // only its creator or an admin
        doDelete("creator", "/api/evals/suites/" + suiteId, 204);
        doGet("creator", "/api/evals/suites/" + suiteId, 404);
        assertThat(doGet("creator", "/api/evals/suites", 200)).isEmpty();
        // archived, not erased: usage and cost of its model and judge calls stay on record
        assertThat(jdbc.sql("SELECT count(*) FROM usage_records").query(Long.class).single()).isEqualTo(usageBefore);
        // the name can be reused once the old suite is gone
        doPost("creator", "/api/evals/suites", Map.of("promptId", pid, "name", "Payslip names"), 201);
    }

    @Test
    void rolesDecideWhoSeesBuildsAndRunsEvals() throws Exception {
        setMode("DEMO");
        long pid = prompt();
        long suiteId = suite(pid);
        // consumers have no access at all
        doGet("consumer", "/api/evals/suites", 403);
        doGet("consumer", "/api/evals/suites/" + suiteId, 403);
        // analysts read but cannot change or run
        assertThat(doGet("analyst", "/api/evals/suites", 200)).hasSize(1);
        doPost("analyst", "/api/evals/suites", Map.of("promptId", pid, "name", "x"), 403);
        doPost("analyst", "/api/evals/suites/" + suiteId + "/cases", Map.of("name", "x"), 403);
        doPost("analyst", "/api/evals/suites/" + suiteId + "/runs", runBody(false), 403);
        // nobody runs an archived prompt
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "ARCHIVED"), 200);
        doPost("admin", "/api/evals/suites/" + suiteId + "/runs", runBody(false), 403);
        // an empty suite cannot run
        long other = doPost("creator", "/api/prompts", Map.of("name", "Other", "userTemplate", "Say hi"), 201).path("id").asLong();
        JsonNode empty = doPost("creator", "/api/evals/suites", Map.of("promptId", other, "name", "Empty"), 201);
        doPost("creator", "/api/evals/suites/" + empty.path("suite").path("id").asLong() + "/runs", runBody(false), 400);
    }

    @Test
    void deletingUsedCaseArchivesItWithoutLosingPastRunResults() throws Exception {
        setMode("DEMO");
        long pid = prompt();
        long suiteId = suite(pid);
        JsonNode run1 = doPost("creator", "/api/evals/suites/" + suiteId + "/runs?wait=true", runBody(false), 202);
        long run1Id = run1.path("run").path("id").asLong();
        assertThat(run1.path("run").path("resultsDone").asInt()).isEqualTo(4);

        JsonNode detailBefore = doGet("creator", "/api/evals/suites/" + suiteId, 200);
        long firstCaseId = detailBefore.path("cases").get(0).path("id").asLong();
        doDelete("creator", "/api/evals/cases/" + firstCaseId, 204);
        doDelete("creator", "/api/evals/cases/" + firstCaseId, 404);

        // Active suite only lists the remaining case and future runs only execute it
        JsonNode detailAfter = doGet("creator", "/api/evals/suites/" + suiteId, 200);
        assertThat(detailAfter.path("suite").path("caseCount").asInt()).isEqualTo(1);
        assertThat(detailAfter.path("cases")).hasSize(1);
        JsonNode run2 = doPost("creator", "/api/evals/suites/" + suiteId + "/runs?wait=true", runBody(false), 202);
        assertThat(run2.path("run").path("resultsExpected").asInt()).isEqualTo(2);

        // Past run retains all 4 results, passRate, leaderboard counts, and both case rows
        JsonNode past = doGet("analyst", "/api/evals/runs/" + run1Id, 200);
        assertThat(past.path("run").path("resultsDone").asInt()).isEqualTo(4);
        assertThat(past.path("run").path("passRate").asDouble()).isEqualTo(run1.path("run").path("passRate").asDouble());
        assertThat(past.path("cases")).hasSize(2);
    }

    @Test
    void draftSuiteRequiresExecutePermissionAndNullModelIdsReturnBadRequest() throws Exception {
        setMode("DEMO");
        long draftPid = prompt();
        doPost("admin", "/api/users", Map.of("username", "tmpcreator2", "displayName", "Tmp Creator 2",
                "password", PW, "roles", List.of("PROMPT_CREATOR")), 201);
        doPost("tmpcreator2", "/api/evals/suites", Map.of("promptId", draftPid, "name", "Unauthorized"), 403);

        long suiteId = suite(draftPid);
        doPost("creator", "/api/evals/suites/" + suiteId + "/runs",
                Map.of("modelIds", Arrays.asList((Long) null)), 400);
    }

    @Test
    void awaitCompleteDeadlineUsesConfiguredTimeoutTimesTwo() {
        long wsId = jdbc.sql("SELECT id FROM workspaces LIMIT 1").query(Long.class).single();
        setSetting("execution.timeout_seconds", "120");
        assertThat(evalService.awaitTimeoutSeconds(wsId)).isEqualTo(240L);
        setSetting("execution.timeout_seconds", "5");
        assertThat(evalService.awaitTimeoutSeconds(wsId)).isEqualTo(10L);
    }

    @Test
    void selfJudgedRunIsAllowedAndFlaggedOnLeaderboard() throws Exception {
        setMode("DEMO");
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");
        long suiteId = suite(prompt());
        JsonNode run = doPost("writer", "/api/evals/suites/" + suiteId + "/runs?wait=true",
                Map.of("modelIds", List.of(m1, m2), "judgeModelId", m1), 202);
        assertThat(run.path("run").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(run.path("run").path("selfJudged").asBoolean()).isTrue();
        for (JsonNode m : run.path("leaderboard")) {
            assertThat(m.path("selfJudged").asBoolean()).isEqualTo(m.path("modelId").asLong() == m1);
        }
    }

    @Test
    void editingCaseAfterRunDoesNotAlterPastRunSnapshot() throws Exception {
        setMode("DEMO");
        long pid = prompt();
        long suiteId = suite(pid);
        JsonNode run = doPost("writer", "/api/evals/suites/" + suiteId + "/runs?wait=true", runBody(false), 202);
        long runId = run.path("run").path("id").asLong();

        JsonNode suiteDetail = doGet("creator", "/api/evals/suites/" + suiteId, 200);
        JsonNode firstCase = suiteDetail.path("cases").get(0);
        long caseId = firstCase.path("id").asLong();
        String originalName = firstCase.path("name").asText();
        String originalExpected = firstCase.path("expectedOutput").asText();
        String originalDoc = firstCase.path("variableValues").path("doc").asText();

        // Edit the live test case completely after run completion
        doPut("creator", "/api/evals/cases/" + caseId, Map.of(
                "name", "Edited Later",
                "variableValues", Map.of("doc", "Changed doc text"),
                "expectedOutput", "{\"employee_name\": \"Changed Person\"}",
                "checks", List.of(Map.of("type", "contains", "value", "Changed"))
        ), 200);

        JsonNode past = doGet("analyst", "/api/evals/runs/" + runId, 200);
        JsonNode snapCase = null;
        for (JsonNode c : past.path("cases")) {
            if (c.path("caseId").asLong() == caseId) snapCase = c;
        }
        assertThat(snapCase).isNotNull();
        assertThat(snapCase.path("name").asText()).isEqualTo(originalName);
        assertThat(snapCase.path("expectedOutput").asText()).isEqualTo(originalExpected);
        assertThat(snapCase.path("variableValues").path("doc").asText()).isEqualTo(originalDoc);
        assertThat(snapCase.path("checks")).hasSize(4);
    }
}
