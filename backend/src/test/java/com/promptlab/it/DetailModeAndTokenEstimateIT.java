package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.experiments.ResponseDetail;
import com.promptlab.providers.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DetailModeAndTokenEstimateIT extends TestSupport {
    @MockitoBean OpenAiAdapter openai;
    @MockitoBean AnthropicAdapter anthropic;

    @BeforeEach
    void setupMocks() {
        setMode("LIVE");
        when(openai.providerCode()).thenReturn("openai");
        when(anthropic.providerCode()).thenReturn("anthropic");
        when(openai.execute(any())).thenReturn(new ProviderResult(
                "Brief answer", new TokenUsage(12, 18, 0, 0, UsageSource.PROVIDER), "NONE", Map.of(), false));
        when(anthropic.execute(any())).thenReturn(new ProviderResult(
                "Brief answer", new TokenUsage(12, 18, 0, 0, UsageSource.PROVIDER), "NONE", Map.of(), false));
    }

    @Test
    void lowDetailCapsMaxOutputTokensInProviderRequestAndLowersEstimateMaxCostWithoutChangingConsumerPermissions() throws Exception {
        long luna = modelId("gpt-6-luna");
        long haiku = modelId("claude-haiku-5-5");

        long pid = doPost("creator", "/api/prompts", Map.of(
                "name", "Detail Check",
                "systemInstructions", "You assist users clearly.",
                "userTemplate", "Explain {{topic}}",
                "outputFormat", "TEXT"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + pid + "/status", Map.of("status", "APPROVED"), 200);

        // Estimate compares provider basis + mode caps (LOW < MEDIUM < HIGH)
        JsonNode lowEst = doPost("consumer", "/api/experiments/estimate", Map.of(
                "promptId", pid, "values", Map.of("topic", "taxes"),
                "modelIds", List.of(luna, haiku), "responseDetail", "LOW"), 200);
        JsonNode highEst = doPost("consumer", "/api/experiments/estimate", Map.of(
                "promptId", pid, "values", Map.of("topic", "taxes"),
                "modelIds", List.of(luna, haiku), "responseDetail", "HIGH"), 200);

        assertThat(lowEst.path("responseDetail").asText()).isEqualTo("LOW");
        assertThat(lowEst.path("basis").asText()).isEqualTo("mixed");
        assertThat(lowEst.path("models").get(0).path("basis").asText()).isEqualTo(ExactTokenCounter.BASIS_EXACT);
        assertThat(lowEst.path("models").get(1).path("basis").asText()).isEqualTo(ExactTokenCounter.BASIS_ESTIMATE);
        assertThat(lowEst.path("models").get(0).path("maxOutputTokens").asInt()).isEqualTo(600);
        assertThat(highEst.path("models").get(0).path("maxOutputTokens").asInt()).isEqualTo(4096);
        assertThat(new BigDecimal(lowEst.path("maxTotal").asText()))
                .isLessThan(new BigDecimal(highEst.path("maxTotal").asText()));

        // Running with LOW passes maxOutputTokens=600 and the LOW system instruction to ProviderRequest and persists responseDetail
        JsonNode runExp = doPost("consumer", "/api/experiments?wait=true", Map.of(
                "promptId", pid, "values", Map.of("topic", "taxes"),
                "modelIds", List.of(luna), "responseDetail", "LOW"), 202);
        assertThat(runExp.path("responseDetail").asText()).isEqualTo("LOW");
        assertThat(runExp.has("systemSnapshot")).isFalse();

        ArgumentCaptor<ProviderRequest> cap = ArgumentCaptor.forClass(ProviderRequest.class);
        verify(openai).execute(cap.capture());
        assertThat(cap.getValue().maxOutputTokens()).isEqualTo(600);
        assertThat(cap.getValue().system()).contains(ResponseDetail.LOW_SYSTEM_LINE);

        // Consumer permissions stay unchanged: still cannot run ad-hoc or override outputFormat
        doPost("consumer", "/api/experiments", Map.of(
                "userTemplate", "Free {{x}}", "modelIds", List.of(luna), "responseDetail", "LOW"), 403);
        doPost("consumer", "/api/experiments", Map.of(
                "promptId", pid, "values", Map.of("topic", "taxes"), "modelIds", List.of(luna),
                "outputFormat", "JSON", "responseDetail", "LOW"), 403);
    }
}
