package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.experiments.ExperimentRepository;
import com.promptlab.experiments.ExperimentRunner;
import com.promptlab.providers.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * LIVE mode with both provider adapters replaced by mocks (no network, no cost).
 * Covers tests 2, 3, 5 (snapshot), 8, 10, 11 and 15.
 */
class LiveProvidersMockedIT extends TestSupport {
    @MockitoBean OpenAiAdapter openai;
    @MockitoBean AnthropicAdapter anthropic;
    @Autowired ExperimentRunner runner;
    @Autowired ExperimentRepository expRepo;

    @BeforeEach
    void live() {
        setMode("LIVE");
        when(openai.providerCode()).thenReturn("openai");
        when(anthropic.providerCode()).thenReturn("anthropic");
    }

    static ProviderResult ok(String text, int in, int out) {
        return new ProviderResult(text, new TokenUsage(in, out, 0, 0, UsageSource.PROVIDER), "NONE", Map.of("responseId", "r"), false);
    }

    Map<String, Object> adhoc(String template, long... models) {
        return Map.of("userTemplate", template, "modelIds", java.util.Arrays.stream(models).boxed().toList(), "outputFormat", "TEXT");
    }

    @Test
    void executesModelsConcurrently() throws Exception {
        when(openai.execute(any())).thenAnswer(i -> { Thread.sleep(700); return ok("A", 10, 5); });
        when(anthropic.execute(any())).thenAnswer(i -> { Thread.sleep(700); return ok("B", 12, 6); });
        long t0 = System.currentTimeMillis();
        JsonNode e = doPost("creator", "/api/experiments?wait=true", adhoc("hello", modelId("gpt-6-luna"), modelId("claude-haiku-5-5")), 202);
        long elapsed = System.currentTimeMillis() - t0;
        assertThat(e.path("runs").findValuesAsText("status")).containsOnly("SUCCEEDED");
        assertThat(elapsed).as("two 700ms calls in parallel").isLessThan(1300);
    }

    @Test
    void partialFailureKeepsSuccessAndRetryRunsOnlyTheFailedModel() throws Exception {
        AtomicInteger anthropicCalls = new AtomicInteger();
        when(openai.execute(any())).thenReturn(ok("{\"employee_name\":\"Meera\",\"gross_salary\":100}", 50, 20));
        when(anthropic.execute(any())).thenAnswer(i -> {
            if (anthropicCalls.incrementAndGet() == 1) throw new ProviderException(ProviderException.Type.RATE_LIMIT, "Anthropic: overloaded", 429, null);
            return ok("{\"employee_name\":\"Meera\",\"gross_salary\":100}", 40, 15);
        });
        Map<String, Object> req = Map.of("userTemplate", "Extract {{doc}}", "values", Map.of("doc", "Employee Name: Meera"),
                "modelIds", List.of(modelId("gpt-6-luna"), modelId("claude-haiku-5-5")), "outputFormat", "JSON", "outputSchema", mapper.readTree(SCHEMA));
        JsonNode e = doPost("creator", "/api/experiments?wait=true", req, 202);
        JsonNode runs = e.path("runs");
        JsonNode okRun = runs.get(0).path("providerCode").asText().equals("openai") ? runs.get(0) : runs.get(1);
        JsonNode badRun = okRun == runs.get(0) ? runs.get(1) : runs.get(0);
        assertThat(okRun.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(okRun.path("jsonParseStatus").asText()).isEqualTo("VALID");
        assertThat(okRun.path("schemaValidationStatus").asText()).isEqualTo("VALID");
        assertThat(okRun.path("usage").path("totalTokens").asInt()).isEqualTo(70);
        assertThat(okRun.path("usage").path("source").asText()).isEqualTo("PROVIDER");
        assertThat(okRun.path("cost").path("basis").asText()).isEqualTo("PROVIDER_USAGE");
        assertThat(badRun.path("status").asText()).isEqualTo("FAILED");
        assertThat(badRun.path("errorType").asText()).isEqualTo("RATE_LIMIT");
        assertThat(badRun.path("usage").isNull()).isTrue();

        JsonNode retried = doPost("creator", "/api/runs/" + badRun.path("id").asLong() + "/retry?wait=true", null, 202);
        assertThat(retried.path("attempt").asInt()).isEqualTo(2);
        JsonNode after = doGet("creator", "/api/experiments/" + e.path("id").asLong(), 200);
        assertThat(after.path("runs")).hasSize(3);
        verify(openai, times(1)).execute(any());     // successful model not repeated
        verify(anthropic, times(2)).execute(any());
        // the first, failed attempt is still in history and marked superseded
        assertThat(after.path("runs").findValuesAsText("status")).containsExactlyInAnyOrder("SUCCEEDED", "FAILED", "SUCCEEDED");
        doPost("creator", "/api/runs/" + badRun.path("id").asLong() + "/retry", null, 409);
    }

    @Test
    void timeoutIsIsolated() throws Exception {
        setSetting("execution.timeout_seconds", "5");
        when(openai.execute(any())).thenAnswer(i -> { Thread.sleep(8000); return ok("late", 1, 1); });
        when(anthropic.execute(any())).thenReturn(ok("fast", 3, 3));
        JsonNode e = doPost("creator", "/api/experiments?wait=true", adhoc("hi", modelId("gpt-6-luna"), modelId("claude-haiku-5-5")), 202);
        assertThat(e.path("runs").findValuesAsText("status")).containsExactlyInAnyOrder("TIMEOUT", "SUCCEEDED");
    }

    @Test
    void historyPersistsWithPromptVersionAndCostSnapshot() throws Exception {
        when(openai.execute(any())).thenReturn(ok("x", 1_000_000, 0));
        when(anthropic.execute(any())).thenReturn(ok("y", 1000, 1000));
        long pid = doPost("creator", "/api/prompts", Map.of("name", "Hist", "userTemplate", "Say {{w}}"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);
        JsonNode e = doPost("creator", "/api/experiments?wait=true",
                Map.of("promptId", pid, "values", Map.of("w", "hi"), "modelIds", List.of(modelId("gpt-6-luna"), modelId("claude-sonnet-5-5"))), 202);
        long expId = e.path("id").asLong();
        assertThat(e.path("promptVersionNumber").asInt()).isEqualTo(1);
        assertThat(e.path("resolvedPrompt").asText()).isEqualTo("Say hi");

        // change the prompt and the price afterwards: history must not move
        doPut("creator", "/api/prompts/" + pid, Map.of("userTemplate", "Shout {{w}}"), 200);
        long luna = modelId("gpt-6-luna");
        doPost("admin", "/api/models/" + luna + "/pricing", Map.of("inputPricePerMtok", 9, "outputPricePerMtok", 9), 201);

        JsonNode again = doGet("analyst", "/api/experiments/" + expId, 200);
        JsonNode lunaRun = again.path("runs").get(0).path("modelIdentifier").asText().equals("gpt-6-luna") ? again.path("runs").get(0) : again.path("runs").get(1);
        assertThat(again.path("promptVersionNumber").asInt()).isEqualTo(1);
        assertThat(again.path("templateSnapshot").asText()).isEqualTo("Say {{w}}");
        assertThat(lunaRun.path("cost").path("pricingVersion").asInt()).isEqualTo(1);
        assertThat(lunaRun.path("cost").path("totalCost").decimalValue()).isEqualByComparingTo("0.10"); // 1M × $0.10/MTok

        JsonNode page = doGet("creator", "/api/experiments?promptId=" + pid + "&size=5", 200);
        assertThat(page.path("total").asInt()).isEqualTo(1);
        assertThat(page.path("items").get(0).path("succeeded").asInt()).isEqualTo(2);
        assertThat(doGet("creator", "/api/experiments?status=FAILED", 200).path("total").asInt()).isZero();
        // another non-privileged user cannot see it
        doGet("consumer", "/api/experiments/" + expId, 404);

        JsonNode analytics = doGet("analyst", "/api/analytics/usage", 200);
        assertThat(analytics.path("totals").path("executions").asInt()).isEqualTo(2);
        assertThat(analytics.path("totals").path("spend_from_provider_usage").decimalValue()).isEqualByComparingTo("0.11200000");
    }

    @Test
    void switchingProvidersMidThreadCarriesHistoryAndMemory() throws Exception {
        when(openai.execute(any())).thenReturn(ok("Use a two-pass extractor: regex first, LLM for leftovers.", 30, 12));
        when(anthropic.execute(any())).thenReturn(ok("Per the saved decision, amounts are integer paise.", 40, 10));
        long thread = doPost("creator", "/api/threads", Map.of("title", "Payslip extraction", "projectId", projectId()), 201).path("id").asLong();
        long luna = modelId("gpt-6-luna"), haiku = modelId("claude-haiku-5-5");

        doPost("creator", "/api/threads/" + thread + "/messages", Map.of("content", "How do we extract gross salary from synthetic payslips?", "modelId", luna), 200);
        JsonNode dec = doPost("creator", "/api/threads/" + thread + "/messages",
                Map.of("content", "Decision: store salary amounts as integer paise, never floats.", "modelId", luna), 200);
        assertThat(dec.path("command").path("memory").path("scope").asText()).isEqualTo("PROJECT");
        assertThat(dec.path("command").path("memory").path("category").asText()).isEqualTo("DECISION");

        JsonNode turn = doPost("creator", "/api/threads/" + thread + "/messages",
                Map.of("content", "Which salary storage format did we pick?", "modelId", haiku), 200);
        assertThat(turn.path("assistantMessage").path("providerCode").asText()).isEqualTo("anthropic");
        assertThat(turn.path("context").path("memories").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(turn.path("context").path("historyMessages").asInt()).isEqualTo(4);

        ArgumentCaptor<ProviderRequest> cap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(anthropic).execute(cap.capture());
        ProviderRequest sent = cap.getValue();
        assertThat(sent.system()).contains("integer paise");
        assertThat(sent.messages()).extracting(ChatMessage::content)
                .contains("How do we extract gross salary from synthetic payslips?", "Use a two-pass extractor: regex first, LLM for leftovers.")
                .last().isEqualTo("Which salary storage format did we pick?");

        JsonNode t = doGet("creator", "/api/threads/" + thread, 200);
        assertThat(t.path("messages")).hasSize(6);
        assertThat(t.path("messages").findValuesAsText("modelIdentifier")).contains("gpt-6-luna", "claude-haiku-5-5");
    }

    @Test
    void failedReplyIsKeptButNeverUsedAsContext() throws Exception {
        when(openai.execute(any())).thenThrow(new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI: boom"));
        when(anthropic.execute(any())).thenReturn(ok("fine", 5, 5));
        long thread = doPost("creator", "/api/threads", Map.of("title", "t"), 201).path("id").asLong();
        JsonNode bad = doPost("creator", "/api/threads/" + thread + "/messages", Map.of("content", "first question", "modelId", modelId("gpt-6-luna")), 200);
        assertThat(bad.path("assistantMessage").path("status").asText()).isEqualTo("FAILED");
        doPost("creator", "/api/threads/" + thread + "/messages", Map.of("content", "second question", "modelId", modelId("claude-haiku-5-5")), 200);
        ArgumentCaptor<ProviderRequest> cap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(anthropic).execute(cap.capture());
        assertThat(cap.getValue().messages()).extracting(ChatMessage::content).containsExactly("first question", "second question");
        assertThat(doGet("creator", "/api/threads/" + thread, 200).path("messages")).hasSize(4); // nothing lost
    }

    @Test
    void externalAppendIsUsedInLaterContext() throws Exception {
        when(anthropic.execute(any())).thenReturn(ok("ok", 5, 5));
        long thread = doPost("creator", "/api/threads", Map.of("title", "ext"), 201).path("id").asLong();
        doPost("creator", "/api/threads/" + thread + "/messages/external",
                Map.of("role", "USER", "content", "From Antigravity: payslip parser uses pdfbox", "clientName", "antigravity"), 201);
        doPost("creator", "/api/threads/" + thread + "/messages/external",
                Map.of("role", "ASSISTANT", "content", "Noted, pdfbox for text extraction.", "clientName", "antigravity", "modelLabel", "external-model"), 201);
        JsonNode rel = doPost("creator", "/api/context/relevant", Map.of("task", "which parser library?", "threadId", thread), 200);
        assertThat(rel.path("recentMessages").findValuesAsText("content")).contains("From Antigravity: payslip parser uses pdfbox");
        doPost("creator", "/api/threads/" + thread + "/messages", Map.of("content", "continue", "modelId", modelId("claude-haiku-5-5")), 200);
        ArgumentCaptor<ProviderRequest> cap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(anthropic).execute(cap.capture());
        assertThat(cap.getValue().messages()).extracting(ChatMessage::content).contains("Noted, pdfbox for text extraction.");
        doPost("consumer", "/api/threads/" + thread + "/messages/external", Map.of("role", "USER", "content", "x"), 404);
    }

    @Test
    void blankTextReplyFailsWithEmptyReplyAndDisabledModelFailsBeforeCall() throws Exception {
        long luna = modelId("gpt-6-luna");
        when(openai.execute(any())).thenReturn(ok("   \n\t", 12, 0));

        JsonNode e = doPost("creator", "/api/experiments?wait=true", adhoc("hello", luna), 202);
        JsonNode run = e.path("runs").get(0);
        assertThat(run.path("status").asText()).isEqualTo("FAILED");
        assertThat(run.path("errorType").asText()).isEqualTo("EMPTY_REPLY");
        assertThat(run.path("usage").path("totalTokens").asInt()).isEqualTo(12);

        // Model disabled before queued run starts fails without calling the provider
        long wsId = jdbc.sql("SELECT id FROM workspaces LIMIT 1").query(Long.class).single();
        long expId = e.path("id").asLong();
        long queuedRunId = expRepo.insertRun(expId, luna, "openai", "gpt-6-luna", 2, run.path("id").asLong(), false);
        doPatch("admin", "/api/models/" + luna, Map.of("enabled", false), 200);
        runner.execute(queuedRunId, wsId);

        ExperimentRepository.RunRow after = expRepo.run(queuedRunId).orElseThrow();
        assertThat(after.status()).isEqualTo("FAILED");
        assertThat(after.errorType()).isEqualTo("MODEL_UNAVAILABLE");
        verify(openai, times(1)).execute(any());
    }

    @Test
    void textModeSendsNoSchemaOrJsonInstructionAndSwitchingJsonPromptToTextClearsSchema() throws Exception {
        long luna = modelId("gpt-6-luna");
        long claude = modelId("claude-haiku-5-5");
        long promptId = doPost("creator", "/api/prompts", Map.of(
                "name", "Switchable prompt",
                "systemInstructions", "Summarize clearly.",
                "userTemplate", "Summarize {{topic}}",
                "outputFormat", "JSON",
                "outputSchema", mapper.readTree(SCHEMA)), 201).path("id").asLong();

        when(openai.execute(any())).thenReturn(ok("Plain text markdown summary.", 10, 6));
        when(anthropic.execute(any())).thenReturn(ok("Plain anthropic text answer.", 10, 6));

        // 1. Overriding the saved JSON prompt to TEXT drops schema and skips JSON instructions/validation
        JsonNode exp = doPost("creator", "/api/experiments?wait=true", Map.of(
                "promptId", promptId,
                "values", Map.of("topic", "TDS rules"),
                "modelIds", List.of(luna, claude),
                "outputFormat", "TEXT"), 202);
        assertThat(exp.path("outputFormat").asText()).isEqualTo("TEXT");
        assertThat(exp.path("outputSchema").isNull()).isTrue();
        for (JsonNode r : exp.path("runs")) {
            assertThat(r.path("structuredOutputMode").asText()).isEqualTo("NONE");
            assertThat(r.path("jsonParseStatus").asText()).isEqualTo("NOT_APPLICABLE");
            assertThat(r.path("schemaValidationStatus").asText()).isEqualTo("NOT_APPLICABLE");
        }

        ArgumentCaptor<ProviderRequest> oaCap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(openai).execute(oaCap.capture());
        ArgumentCaptor<ProviderRequest> antCap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(anthropic).execute(antCap.capture());
        for (ProviderRequest sent : List.of(oaCap.getValue(), antCap.getValue())) {
            assertThat(sent.wantsJson()).isFalse();
            assertThat(sent.outputFormat()).isEqualTo("TEXT");
            assertThat(sent.schema()).isNull();
            assertThat(sent.system()).isEqualTo("Summarize clearly.");
            assertThat(sent.system()).doesNotContain("Respond with a single valid JSON").doesNotContain("<json_schema>");
        }

        // 2. Switching the existing JSON prompt itself to TEXT clears outputSchema cleanly
        JsonNode updated = doPut("creator", "/api/prompts/" + promptId, Map.of(
                "systemInstructions", "Summarize clearly.",
                "userTemplate", "Summarize {{topic}}",
                "outputFormat", "TEXT"), 200);
        assertThat(updated.path("currentVersion").path("versionNumber").asInt()).isEqualTo(2);
        assertThat(updated.path("currentVersion").path("outputFormat").asText()).isEqualTo("TEXT");
        assertThat(updated.path("currentVersion").path("outputSchema").isNull()).isTrue();
    }
}
