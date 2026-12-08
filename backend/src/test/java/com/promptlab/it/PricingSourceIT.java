package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.models.Pricing;
import com.promptlab.models.PricingSource;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Integration tests for LiteLLM pricing preview, community source versioning, and admin-price precedence. */
class PricingSourceIT extends TestSupport {
    @Autowired ModelRegistryService registry;

    @Test
    void previewAndImportRespectAdminPricesUnlessOverwriteRequested() throws Exception {
        // Register an unpriced Gemini-via-OpenAI model and a completely unknown model
        long gemId = doPost("admin", "/api/models", Map.of(
                "providerCode", "openai",
                "modelIdentifier", "models/gemini-2.5-flash",
                "displayName", "Gemini 2.5 Flash"), 201).path("id").asLong();
        long unknownId = doPost("admin", "/api/models", Map.of(
                "providerCode", "openai",
                "modelIdentifier", "acme-proprietary-v1",
                "displayName", "Acme v1"), 201).path("id").asLong();

        // Admin manually sets a price for gpt-5-nano (already seeded by TestSupport as ADMIN price)
        long nanoId = modelId("gpt-5-nano");

        // Serve a fake remote LiteLLM JSON over localhost
        String remoteJson = """
                {
                  "gemini/gemini-2.5-flash": {
                    "litellm_provider": "gemini",
                    "input_cost_per_token": 3.5e-7,
                    "output_cost_per_token": 2.8e-6,
                    "cache_read_input_token_cost": 3.5e-8,
                    "max_input_tokens": 1048576,
                    "max_output_tokens": 65536,
                    "mode": "chat"
                  },
                  "gpt-5-nano": {
                    "litellm_provider": "openai",
                    "input_cost_per_token": 9e-8,
                    "output_cost_per_token": 8e-7,
                    "max_input_tokens": 272000,
                    "max_output_tokens": 128000,
                    "mode": "chat"
                  }
                }
                """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/prices.json", ex -> {
            byte[] b = remoteJson.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            // Exercise HTTP endpoint RBAC (non-admin denied)
            doPost("creator", "/api/pricing/litellm/preview", Map.of("refreshRemote", false), 403);
            doPost("creator", "/api/pricing/litellm/import", Map.of("overwriteAdmin", false), 403);

            // Preview from bundled catalog via REST API
            JsonNode restPreview = doPost("admin", "/api/pricing/litellm/preview", Map.of("refreshRemote", false), 200);
            assertThat(restPreview.path("sourceMode").asText()).isEqualTo("BUNDLED");
            assertThat(restPreview.path("catalogSize").asInt()).isGreaterThan(500);

            // Direct remote download via configurable URL (avoids external network during tests)
            var remoteSource = testSource(registry, jdbc, "http://127.0.0.1:" + server.getAddress().getPort() + "/prices.json");
            PricingSource.PreviewResult preview = remoteSource.preview(true);
            assertThat(preview.sourceMode()).isEqualTo("REMOTE");

            PricingSource.PreviewItem gemPrev = preview.items().stream().filter(i -> i.modelId() == gemId).findFirst().orElseThrow();
            assertThat(gemPrev.action()).isEqualTo("CREATE");
            assertThat(gemPrev.imported().priceSource()).isEqualTo("COMMUNITY");

            PricingSource.PreviewItem nanoPrev = preview.items().stream().filter(i -> i.modelId() == nanoId).findFirst().orElseThrow();
            assertThat(nanoPrev.action()).isEqualTo("PROTECTED_ADMIN");
            assertThat(nanoPrev.adminEntered()).isTrue();

            // Import with overwriteAdmin = false: updates gemini, leaves admin-entered gpt-5-nano untouched, unknown stays unpriced
            PricingSource.ImportResult res1 = remoteSource.applyImport(new PricingSource.ImportRequest(false, true, null));
            assertThat(res1.updatedCount()).isGreaterThanOrEqualTo(1);
            assertThat(res1.skippedAdminCount()).isGreaterThanOrEqualTo(1);

            Pricing gemPricing = registry.activePricing(gemId).orElseThrow();
            assertThat(gemPricing.priceSource()).isEqualTo("COMMUNITY");
            assertThat(gemPricing.inputPricePerMtok()).isEqualByComparingTo("0.350000");
            assertThat(gemPricing.notes()).contains("community source");
            assertThat(registry.get(gemId).contextWindowTokens()).isEqualTo(1048576);
            assertThat(registry.get(gemId).maxOutputTokens()).isEqualTo(65536);

            // Admin price preserved!
            Pricing nanoAfter = registry.activePricing(nanoId).orElseThrow();
            assertThat(nanoAfter.priceSource()).isEqualTo("ADMIN");
            assertThat(nanoAfter.inputPricePerMtok()).isEqualByComparingTo("0.05");

            // Unknown model still has no active pricing
            assertThat(registry.activePricing(unknownId)).isEmpty();

            // Import with overwriteAdmin = true creates new COMMUNITY version for gpt-5-nano
            PricingSource.ImportResult res2 = remoteSource.applyImport(
                    new PricingSource.ImportRequest(true, true, List.of(nanoId)));
            assertThat(res2.updatedCount()).isEqualTo(1);
            Pricing nanoOverwritten = registry.activePricing(nanoId).orElseThrow();
            assertThat(nanoOverwritten.version()).isEqualTo(2);
            assertThat(nanoOverwritten.priceSource()).isEqualTo("COMMUNITY");
            assertThat(nanoOverwritten.inputPricePerMtok()).isEqualByComparingTo("0.090000");
        } finally {
            server.stop(0);
        }
    }

    private static PricingSource testSource(ModelRegistryService reg, JdbcClient jdbc, String url) throws Exception {
        var ctor = PricingSource.class.getDeclaredConstructor(ModelRegistryService.class, JdbcClient.class, String.class, Duration.class);
        ctor.setAccessible(true);
        return ctor.newInstance(reg, jdbc, url, Duration.ofSeconds(5));
    }
}
