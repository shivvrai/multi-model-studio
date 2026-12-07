package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.seed.DemoDataSeeder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Test 16: DEMO mode works with no provider credentials; LIVE mode without credentials fails clearly. */
class DemoModeIT extends TestSupport {
    Map<String, Object> payslipRun() throws Exception {
        long pid = doPost("creator", "/api/prompts", Map.of("name", "Payslip", "userTemplate", "Extract {{doc}}", "outputFormat", "JSON",
                "outputSchema", mapper.readTree(SCHEMA)), 201).path("id").asLong();
        return Map.of("promptId", pid, "values", Map.of("doc", DemoDataSeeder.SAMPLE_PAYSLIP),
                "modelIds", List.of(modelId("gpt-6-luna"), modelId("claude-haiku-5-5")));
    }

    @Test
    void demoModeNeedsNoCredentialsAndIsLabelled() throws Exception {
        setMode("DEMO");
        JsonNode e = doPost("creator", "/api/experiments?wait=true", payslipRun(), 202);
        assertThat(e.path("executionMode").asText()).isEqualTo("DEMO");
        for (JsonNode r : e.path("runs")) {
            assertThat(r.path("status").asText()).isEqualTo("SUCCEEDED");
            assertThat(r.path("demo").asBoolean()).isTrue();
            assertThat(r.path("usage").path("source").asText()).isEqualTo("DEMO");
            assertThat(r.path("cost").path("basis").asText()).isEqualTo("DEMO");
            assertThat(r.path("schemaValidationStatus").asText()).isEqualTo("VALID");
            assertThat(mapper.readTree(r.path("responseText").asText()).path("employee_name").asText()).isEqualTo("Meera Iyer");
        }
        assertThat(doGet("analyst", "/api/analytics/usage?basis=LIVE", 200).path("totals").path("executions").asInt()).isZero();
        assertThat(doGet("analyst", "/api/analytics/usage?basis=DEMO", 200).path("totals").path("executions").asInt()).isEqualTo(2);
    }

    @Test
    void demoFailureInjectionAndFlakyRetry() throws Exception {
        setMode("DEMO");
        JsonNode e = doPost("creator", "/api/experiments?wait=true", Map.of("userTemplate", "hello [[demo:flaky:anthropic]]",
                "modelIds", List.of(modelId("gpt-6-luna"), modelId("claude-haiku-5-5"))), 202);
        JsonNode failed = null;
        for (JsonNode r : e.path("runs")) if (r.path("status").asText().equals("FAILED")) failed = r;
        assertThat(failed).isNotNull();
        assertThat(failed.path("providerCode").asText()).isEqualTo("anthropic");
        JsonNode retry = doPost("creator", "/api/runs/" + failed.path("id").asLong() + "/retry?wait=true", null, 202);
        assertThat(doGet("creator", "/api/runs/" + retry.path("id").asLong(), 200).path("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void liveModeWithoutKeysFailsClearlyAndNeverFakesSuccess() throws Exception {
        setMode("LIVE");
        JsonNode e = doPost("creator", "/api/experiments?wait=true", payslipRun(), 202);
        for (JsonNode r : e.path("runs")) {
            assertThat(r.path("status").asText()).isEqualTo("FAILED");
            assertThat(r.path("errorType").asText()).isEqualTo("MISSING_CREDENTIALS");
            assertThat(r.path("errorMessage").asText()).containsAnyOf("OPENAI_API_KEY", "ANTHROPIC_API_KEY");
            assertThat(r.path("responseText").isNull()).isTrue();
        }
        long thread = doPost("creator", "/api/threads", Map.of("title", "x"), 201).path("id").asLong();
        JsonNode turn = doPost("creator", "/api/threads/" + thread + "/messages", Map.of("content", "hi", "modelId", modelId("claude-haiku-5-5")), 200);
        assertThat(turn.path("assistantMessage").path("status").asText()).isEqualTo("FAILED");
        assertThat(turn.path("userMessage").path("content").asText()).isEqualTo("hi");
    }

    @Test
    void settingsExposeKeyPresenceButNeverKeys() throws Exception {
        JsonNode s = doGet("consumer", "/api/settings", 200);
        assertThat(s.path("providerCredentials").path("openai").asBoolean()).isFalse();
        assertThat(s.path("settings")).isEmpty();
        assertThat(s.toString()).doesNotContain("sk-");
        assertThat(doGet("admin", "/api/settings", 200).path("settings").has("chat.system_instructions")).isTrue();
        doPut("consumer", "/api/settings", Map.of("execution.mode", "LIVE"), 403);
        assertThat(doPut("admin", "/api/settings", Map.of("execution.mode", "live"), 200).path("executionMode").asText()).isEqualTo("LIVE");
        doPut("admin", "/api/settings", Map.of("execution.mode", "SOMETIMES"), 400);
    }

    @Test
    void analyticsCountsUnpricedModelsAndIsolatesFailedRunsByBasis() throws Exception {
        setMode("DEMO");
        long unpricedId = doPost("admin", "/api/models",
                Map.of("providerCode", "openai", "modelIdentifier", "qa-unpriced-demo"), 201).path("id").asLong();
        long pricedId = modelId("gpt-6-luna");

        doPost("creator", "/api/experiments?wait=true",
                Map.of("userTemplate", "Hello", "modelIds", List.of(pricedId, unpricedId)), 202);
        doPost("creator", "/api/experiments?wait=true",
                Map.of("userTemplate", "Fail [[demo:fail:openai]]", "modelIds", List.of(pricedId)), 202);

        JsonNode demoStats = doGet("analyst", "/api/analytics/usage?basis=DEMO", 200);
        assertThat(demoStats.path("totals").path("executions").asInt()).isEqualTo(2);
        assertThat(demoStats.path("failedRuns").asInt()).isEqualTo(1);
        assertThat(demoStats.path("byModel").findValuesAsText("model_identifier"))
                .containsExactlyInAnyOrder("gpt-6-luna", "qa-unpriced-demo");

        JsonNode liveStats = doGet("analyst", "/api/analytics/usage?basis=LIVE", 200);
        assertThat(liveStats.path("totals").path("executions").asInt()).isZero();
        assertThat(liveStats.path("byModel")).isEmpty();
        assertThat(liveStats.path("failedRuns").asInt()).isZero();
    }

    @Test
    void tokenLimitsAreValidatedAndEnforcedAcrossPlaygroundAndCompare() throws Exception {
        setMode("DEMO");
        // Max output tokens cannot exceed context window on create or update
        doPost("admin", "/api/models", Map.of(
                "providerCode", "openai",
                "modelIdentifier", "bad-limit-model",
                "contextWindowTokens", 2048,
                "maxOutputTokens", 4096), 400);

        long smallId = doPost("admin", "/api/models", Map.of(
                "providerCode", "openai",
                "modelIdentifier", "small-ctx-model",
                "contextWindowTokens", 2000,
                "maxOutputTokens", 1000), 201).path("id").asLong();

        doPatch("admin", "/api/models/" + smallId, Map.of("maxOutputTokens", 2500), 400);

        long bigId = modelId("gpt-6-luna");
        String largePrompt = "word ".repeat(2000); // ~10,000 chars (~2,500 tokens > 2,000 context window)

        // Playground: small model fails pre-flight with CONTEXT_WINDOW_EXCEEDED while large model still succeeds
        JsonNode exp = doPost("creator", "/api/experiments?wait=true", Map.of(
                "userTemplate", largePrompt,
                "modelIds", List.of(smallId, bigId)), 202);
        JsonNode smallRun = null, bigRun = null;
        for (JsonNode r : exp.path("runs")) {
            if (r.path("modelId").asLong() == smallId) smallRun = r;
            if (r.path("modelId").asLong() == bigId) bigRun = r;
        }
        assertThat(smallRun).isNotNull();
        assertThat(smallRun.path("status").asText()).isEqualTo("FAILED");
        assertThat(smallRun.path("errorType").asText()).isEqualTo("CONTEXT_WINDOW_EXCEEDED");
        assertThat(bigRun).isNotNull();
        assertThat(bigRun.path("status").asText()).isEqualTo("SUCCEEDED");

        // Compare Chat: small model fails pre-flight while large model answers cleanly
        long sid = doPost("creator", "/api/compare-chats",
                Map.of("title", "Context cap compare", "modelIds", List.of(smallId, bigId)), 201).path("id").asLong();
        long tid = doPost("creator", "/api/compare-chats/" + sid + "/turns", Map.of("question", largePrompt), 201).path("id").asLong();
        JsonNode smallReply = doPost("creator", "/api/compare-chats/turns/" + tid + "/answers/" + smallId + "?retry=false", null, 200);
        JsonNode bigReply = doPost("creator", "/api/compare-chats/turns/" + tid + "/answers/" + bigId + "?retry=false", null, 200);
        assertThat(smallReply.path("status").asText()).isEqualTo("FAILED");
        assertThat(smallReply.path("errorMessage").asText()).startsWith("CONTEXT_WINDOW_EXCEEDED:");
        assertThat(bigReply.path("status").asText()).isEqualTo("COMPLETE");
    }
}
