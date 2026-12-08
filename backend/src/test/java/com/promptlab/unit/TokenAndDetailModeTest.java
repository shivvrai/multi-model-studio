package com.promptlab.unit;

import com.fasterxml.jackson.databind.JsonNode;
import com.knuddels.jtokkit.api.EncodingType;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import com.promptlab.experiments.ResponseDetail;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.Pricing;
import com.promptlab.providers.*;
import com.promptlab.usage.CostCalculator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TokenAndDetailModeTest {

    @Test
    void jtokkitCountsProseAndJsonMoreAccuratelyThanCharsDividedByFour() {
        assertThat(TokenUsage.encodingTypeFor("openai", "gpt-6-luna")).isEqualTo(EncodingType.O200K_BASE);
        assertThat(TokenUsage.encodingTypeFor("openai", "gpt-4o")).isEqualTo(EncodingType.O200K_BASE);
        assertThat(TokenUsage.encodingTypeFor("openai", "gpt-3.5-turbo")).isEqualTo(EncodingType.CL100K_BASE);
        assertThat(TokenUsage.encodingTypeFor("openai", "gpt-4")).isEqualTo(EncodingType.CL100K_BASE);

        String prose = "PromptLab compares multiple language models side by side and tracks token spend cleanly.";
        int legacyProse = (int) Math.ceil(prose.length() / 4.0);
        int bpeProse = TokenUsage.estimateTokens(prose, EncodingType.O200K_BASE);
        assertThat(bpeProse).isPositive().isNotEqualTo(legacyProse);

        String json = "{\"employee_name\":\"Meera Iyer\",\"gross_salary\":1850000,\"currency\":\"INR\",\"notes\":[\"a\",\"b\",\"c\"]}";
        int legacyJson = (int) Math.ceil(json.length() / 4.0);
        int bpeJson = TokenUsage.estimateTokens(json, EncodingType.O200K_BASE);
        assertThat(bpeJson).isPositive();
        assertThat(bpeJson).isNotEqualTo(legacyJson);

        // Framing overhead (+4 per message, +3 reply priming) and non-native schema text are counted
        ModelInfo noNative = model("anthropic", "claude-haiku-5-5", false, false, false, 200000, 16384);
        JsonNode schema = Jsons.read("{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\"}}}");
        int withoutSchema = TokenUsage.estimateRequestTokens(noNative, "Sys", List.of(ChatMessage.user("Hi")), "TEXT", null);
        int withSchema = TokenUsage.estimateRequestTokens(noNative, "Sys", List.of(ChatMessage.user("Hi")), "JSON", schema);
        assertThat(withoutSchema).isGreaterThan(TokenUsage.estimateTokens("Sys") + TokenUsage.estimateTokens("Hi"));
        assertThat(withSchema).isGreaterThan(withoutSchema);
    }

    @Test
    void detailModeLimitsAndClampingRespectModelAndWorkspaceCaps() {
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.LOW, "TEXT", 16384, 4096, false, 1500)).isEqualTo(600);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.MEDIUM, "TEXT", 16384, 4096, false, 1500)).isEqualTo(1500);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.HIGH, "TEXT", 16384, 4096, false, 1500)).isEqualTo(4096);

        // Clamping to smaller modelMax or workspaceMax
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.LOW, "TEXT", 400, 4096, false, 1500)).isEqualTo(400);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.MEDIUM, "TEXT", 16384, 1000, false, 1500)).isEqualTo(1000);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.HIGH, "TEXT", 2048, 4096, false, 1500)).isEqualTo(2048);
    }

    @Test
    void jsonModeIsNeverLimitedByLowOrMediumDetail() {
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.LOW, "JSON", 16384, 4096, false, 1500)).isEqualTo(4096);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.MEDIUM, "JSON", 16384, 4096, false, 1500)).isEqualTo(4096);
        assertThat(ResponseDetail.computeMaxOutputTokens(ResponseDetail.HIGH, "JSON", 16384, 4096, false, 1500)).isEqualTo(4096);

        assertThat(ResponseDetail.systemLine(ResponseDetail.LOW, "TEXT")).isEqualTo(ResponseDetail.LOW_SYSTEM_LINE);
        assertThat(ResponseDetail.systemLine(ResponseDetail.MEDIUM, "TEXT")).isNull();
        assertThat(ResponseDetail.systemLine(ResponseDetail.HIGH, "TEXT")).isEqualTo(ResponseDetail.HIGH_SYSTEM_LINE);
        assertThat(ResponseDetail.systemLine(ResponseDetail.LOW, "JSON")).isEqualTo(ResponseDetail.LOW_JSON_SYSTEM_LINE);
        assertThat(ResponseDetail.systemLine(ResponseDetail.MEDIUM, "JSON")).isNull();
        assertThat(ResponseDetail.systemLine(ResponseDetail.HIGH, "JSON")).isNull();
    }

    @Test
    void thinkingModelsReceiveReasoningAllowanceOnTopOfWindow() {
        ModelInfo geminiFlash = model("openai", "models/gemini-3-flash-preview", true, true, false, 1000000, 8192);
        ModelInfo standardOpenAi = model("openai", "gpt-6-luna", true, true, false, 272000, 8192);
        ModelInfo effortOpenAi = model("openai", "o3-mini", true, true, true, 200000, 8192);

        assertThat(ResponseDetail.isThinkingModel(geminiFlash, false)).isTrue();
        assertThat(ResponseDetail.isThinkingModel(standardOpenAi, false)).isFalse();
        assertThat(ResponseDetail.isThinkingModel(standardOpenAi, true)).isTrue();
        assertThat(ResponseDetail.isThinkingModel(effortOpenAi, false)).isTrue();

        int lowThinkingCap = ResponseDetail.computeMaxOutputTokens(ResponseDetail.LOW, "TEXT", 8192, 4096, true, 1500);
        int medThinkingCap = ResponseDetail.computeMaxOutputTokens(ResponseDetail.MEDIUM, "TEXT", 8192, 4096, true, 1500);
        assertThat(lowThinkingCap).isEqualTo(2100);
        assertThat(medThinkingCap).isEqualTo(3000);
    }

    @Test
    void providerBasisLabelsOpenAiExactAndCompatibleOrOtherEstimateWithSilentFallback() {
        AppProperties openAiProps = AppProperties.of("LIVE", "sk-x", "", "https://api.openai.com/v1");
        AppProperties geminiViaOpenAiProps = AppProperties.of("LIVE", "gk-x", "", "https://generativelanguage.googleapis.com/v1beta/openai");
        ExactTokenCounter openAiCounter = new ExactTokenCounter(openAiProps, new MockEnvironment());
        ExactTokenCounter compatCounter = new ExactTokenCounter(geminiViaOpenAiProps, new MockEnvironment());

        ModelInfo trueOpenAi = model("openai", "gpt-6-luna", true, true, false, 128000, 4096);
        ModelInfo geminiModel = model("openai", "models/gemini-3-flash-preview", true, true, false, 128000, 4096);
        ModelInfo anthropicModel = model("anthropic", "claude-haiku-5-5", true, false, false, 200000, 4096);

        assertThat(openAiCounter.countInputTokens(trueOpenAi, "", List.of(ChatMessage.user("hello")), "TEXT", null, false).basis())
                .isEqualTo(ExactTokenCounter.BASIS_EXACT);
        assertThat(openAiCounter.countInputTokens(anthropicModel, "", List.of(ChatMessage.user("hello")), "TEXT", null, false).basis())
                .isEqualTo(ExactTokenCounter.BASIS_ESTIMATE);
        assertThat(compatCounter.countInputTokens(geminiModel, "", List.of(ChatMessage.user("hello")), "TEXT", null, false).basis())
                .isEqualTo(ExactTokenCounter.BASIS_ESTIMATE);

        // Even when exactTokenCount=true with unreachable endpoint, falls back silently to local count and estimate basis
        AppProperties badRemote = new AppProperties("LIVE", "sk", "ak", "http://127.0.0.1:1/openai", "http://127.0.0.1:1/anthropic",
                null, null, false, false, "pw", "", true);
        ExactTokenCounter fallbackCounter = new ExactTokenCounter(badRemote, new MockEnvironment());
        var res = fallbackCounter.countInputTokens(anthropicModel, "sys", List.of(ChatMessage.user("hello")), "TEXT", null, false);
        assertThat(res.tokens()).isPositive();
        assertThat(res.basis()).isEqualTo(ExactTokenCounter.BASIS_ESTIMATE);
    }

    @Test
    void maxCostUsesDetailModeLimitAndDemoAdapterScalesReplyLength() {
        Pricing pricing = new Pricing(1L, 1L, 1, BigDecimal.valueOf(1.0), BigDecimal.valueOf(4.0),
                null, null, null, null, null, null, null, null, true, null);
        int lowCap = ResponseDetail.computeMaxOutputTokens(ResponseDetail.LOW, "TEXT", 16384, 4096, false, 1500);
        int medCap = ResponseDetail.computeMaxOutputTokens(ResponseDetail.MEDIUM, "TEXT", 16384, 4096, false, 1500);
        int highCap = ResponseDetail.computeMaxOutputTokens(ResponseDetail.HIGH, "TEXT", 16384, 4096, false, 1500);

        BigDecimal lowMaxCost = CostCalculator.calculate(pricing, new TokenUsage(100, lowCap, 0, 0, UsageSource.ESTIMATED)).totalCost();
        BigDecimal medMaxCost = CostCalculator.calculate(pricing, new TokenUsage(100, medCap, 0, 0, UsageSource.ESTIMATED)).totalCost();
        BigDecimal highMaxCost = CostCalculator.calculate(pricing, new TokenUsage(100, highCap, 0, 0, UsageSource.ESTIMATED)).totalCost();
        assertThat(lowMaxCost).isLessThan(medMaxCost).isLessThan(highMaxCost);

        DemoAdapter demo = new DemoAdapter();
        String lowSys = ResponseDetail.effectiveSystem("Helpful.", ResponseDetail.LOW, "TEXT");
        String medSys = ResponseDetail.effectiveSystem("Helpful.", ResponseDetail.MEDIUM, "TEXT");
        String highSys = ResponseDetail.effectiveSystem("Helpful.", ResponseDetail.HIGH, "TEXT");
        String lowText = demo.execute(new ProviderRequest("openai", "gpt-6-luna", lowSys, List.of(ChatMessage.user("Explain billing")), "TEXT", null, lowCap, true, true)).text();
        String medText = demo.execute(new ProviderRequest("openai", "gpt-6-luna", medSys, List.of(ChatMessage.user("Explain billing")), "TEXT", null, medCap, true, true)).text();
        String highText = demo.execute(new ProviderRequest("openai", "gpt-6-luna", highSys, List.of(ChatMessage.user("Explain billing")), "TEXT", null, highCap, true, true)).text();
        assertThat(lowText.length()).isLessThan(medText.length()).isLessThan(highText.length());
    }

    private static ModelInfo model(String provider, String id, boolean nativeSchema, boolean jsonMode, boolean effort, int ctx, int maxOut) {
        return new ModelInfo(1L, provider, id, id, nativeSchema, jsonMode, effort, ctx, maxOut, true, true, "MANUAL", null, null, null);
    }
}
