package com.promptlab.models;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit tests for {@link PricingSource} LiteLLM JSON parsing, $/MTok conversion, and prefix matching. */
class PricingSourceTest {

    @Test
    void mapsTokensCacheReadContextLimitsAndPrefixes() throws Exception {
        String sampleJson = """
                {
                  "sample_spec": {"litellm_provider": "openai"},
                  "gemini/gemini-2.5-flash": {
                    "litellm_provider": "gemini",
                    "input_cost_per_token": 3e-7,
                    "output_cost_per_token": 2.5e-6,
                    "cache_read_input_token_cost": 3e-8,
                    "max_input_tokens": 1048576,
                    "max_output_tokens": 65536,
                    "mode": "chat"
                  },
                  "gpt-5-nano": {
                    "litellm_provider": "openai",
                    "input_cost_per_token": 5e-8,
                    "output_cost_per_token": 4e-7,
                    "cache_read_input_token_cost": 5e-9,
                    "max_input_tokens": 272000,
                    "max_output_tokens": 128000,
                    "mode": "chat"
                  },
                  "claude-sonnet-4-5": {
                    "litellm_provider": "anthropic",
                    "input_cost_per_token": 3e-6,
                    "output_cost_per_token": 1.5e-5,
                    "cache_read_input_token_cost": 3e-7,
                    "max_input_tokens": 200000,
                    "max_output_tokens": 64000,
                    "input_cost_per_token_above_200k_tokens": 6e-6,
                    "output_cost_per_token_above_200k_tokens": 2.25e-5,
                    "mode": "chat"
                  },
                  "text-embedding-3-small": {
                    "litellm_provider": "openai",
                    "input_cost_per_token": 2e-8,
                    "output_cost_per_token": 0,
                    "mode": "embedding"
                  }
                }
                """;
        Map<String, PricingSource.MappedEntry> map = PricingSource.parseJson(
                new ByteArrayInputStream(sampleJson.getBytes(StandardCharsets.UTF_8)));

        assertThat(map).doesNotContainKeys("sample_spec", "text-embedding-3-small");

        // Handle Google OpenAI-compat models/ prefix -> gemini/gemini-2.5-flash
        PricingSource.MappedEntry gemini = PricingSource.find(map, "openai", "models/gemini-2.5-flash", null).orElseThrow();
        assertThat(gemini.key()).isEqualTo("gemini/gemini-2.5-flash");
        assertThat(gemini.inputPricePerMtok()).isEqualByComparingTo("0.300000");
        assertThat(gemini.outputPricePerMtok()).isEqualByComparingTo("2.500000");
        assertThat(gemini.cachedInputPricePerMtok()).isEqualByComparingTo("0.030000");
        assertThat(gemini.contextWindowTokens()).isEqualTo(1048576);
        assertThat(gemini.maxOutputTokens()).isEqualTo(65536);

        // Date-suffixed OpenAI model matches base key
        PricingSource.MappedEntry nano = PricingSource.find(map, "openai", "openai/gpt-5-nano-2025-08-07", null).orElseThrow();
        assertThat(nano.key()).isEqualTo("gpt-5-nano");
        assertThat(nano.inputPricePerMtok()).isEqualByComparingTo("0.050000");
        assertThat(nano.outputPricePerMtok()).isEqualByComparingTo("0.400000");
        assertThat(nano.cachedInputPricePerMtok()).isEqualByComparingTo("0.005000");

        // Long-context tier above 200k mapped cleanly
        PricingSource.MappedEntry claude = PricingSource.find(map, "anthropic", "claude-sonnet-4-5-20250929", null).orElseThrow();
        assertThat(claude.longContextThresholdTokens()).isEqualTo(200_000);
        assertThat(claude.longInputPricePerMtok()).isEqualByComparingTo("6.000000");
        assertThat(claude.longOutputPricePerMtok()).isEqualByComparingTo("22.500000");

        // Unknown model stays unmatched
        assertThat(PricingSource.find(map, "openai", "acme-unknown-model", null)).isEmpty();
    }

    @Test
    void bundledLiteLlmCatalogLoadsAndMatchesCommonModels() {
        PricingSource source = new PricingSource(null, null, PricingSource.DEFAULT_REMOTE_URL, Duration.ofSeconds(5));
        assertThat(source.bundledSize()).isGreaterThan(500);
        assertThat(source.findBundled("openai", "models/gemini-2.5-flash", null)).isPresent();
        assertThat(source.findBundled("openai", "gpt-5-nano", null)).isPresent();
        assertThat(source.findBundled("anthropic", "claude-sonnet-4-5", null)).isPresent();
        assertThat(source.findBundled("openai", "totally-nonexistent-model-xyz", null)).isEmpty();
    }
}
