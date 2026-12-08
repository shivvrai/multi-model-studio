package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.config.AppProperties;
import com.promptlab.models.ModelDiscoveryService;
import com.promptlab.models.ModelDiscoveryService.ProviderSync;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.models.PriceCatalog;
import com.promptlab.models.Pricing;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Models come from the API keys: fake OpenAI-compatible and Anthropic servers answer List Models, and the registry
 * must follow whatever they list (no built-in model names).
 */
class ModelDiscoveryIT extends TestSupport {
    @Autowired ModelRegistryService registry;
    @Autowired PriceCatalog catalog;
    @Autowired TransactionTemplate tx;

    HttpServer server;
    String base;
    final AtomicReference<String> openAiModels = new AtomicReference<>();
    final AtomicReference<String> anthropicModels = new AtomicReference<>();

    static final String OPENAI_LIST = """
            {"object":"list","data":[
              {"id":"gpt-6.2-sol","object":"model","created":1790000000,"owned_by":"openai"},
              {"id":"acme-chat-1","object":"model","created":1780000000,"owned_by":"acme","context_length":64000},
              {"id":"text-embedding-3-small","object":"model","created":1700000000,"owned_by":"openai"},
              {"id":"whisper-1","object":"model","created":1700000000,"owned_by":"openai"}]}""";

    static final String ANTHROPIC_LIST = """
            {"data":[
              {"type":"model","id":"claude-test-1","display_name":"Claude Sonnet 5.5","created_at":"2026-10-01T00:00:00Z",
               "max_input_tokens":1000000,"max_tokens":64000,"lifecycle":"active",
               "capabilities":{"structured_outputs":{"supported":true},"effort":{"supported":true}}},
              {"type":"model","id":"claude-old-1","display_name":"Old Claude","created_at":"2024-01-01T00:00:00Z",
               "lifecycle":"deprecated","capabilities":{"structured_outputs":{"supported":false},"effort":{"supported":false}}}],
             "has_more":false,"first_id":"claude-test-1","last_id":"claude-old-1"}""";

    @BeforeEach
    void startFakeProviders() throws Exception {
        openAiModels.set(OPENAI_LIST);
        anthropicModels.set(ANTHROPIC_LIST);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/openai/models", ex -> {
            boolean ok = "Bearer sk-good".equals(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] body = (ok ? openAiModels.get() : "{\"error\":{\"message\":\"bad key\"}}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ok ? 200 : 401, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/models", ex -> {
            // the SDK sends the key as x-api-key or, on newer API versions, as a bearer token
            boolean ok = "sk-ant-good".equals(ex.getRequestHeaders().getFirst("x-api-key"))
                    || "Bearer sk-ant-good".equals(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] body = (ok ? anthropicModels.get()
                    : "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ok ? 200 : 401, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() { server.stop(0); }

    ModelDiscoveryService discovery(String openaiKey, String anthropicKey, String openaiPins, String anthropicPins) {
        AppProperties p = new AppProperties("auto", openaiKey, anthropicKey, base + "/openai", base, openaiPins, anthropicPins,
                false, true, PW, "");
        return new ModelDiscoveryService(jdbc, p, registry, catalog, tx);
    }

    static ProviderSync of(ModelDiscoveryService.SyncResult r, String provider) {
        return r.providers().stream().filter(p -> p.provider().equals(provider)).findFirst().orElseThrow();
    }

    Map<String, Object> row(String id) {
        return jdbc.sql("SELECT * FROM models WHERE model_identifier = ?").param(id).query().singleRow();
    }

    @Test
    void registersExactlyWhatEachKeyListsWithCapabilitiesAndCatalogPrices() throws Exception {
        var r = discovery("sk-good", "sk-ant-good", null, null).sync();

        ProviderSync ant = of(r, "anthropic");
        assertThat(ant.status()).as(ant.message()).isEqualTo("OK");
        assertThat(ant.models()).containsExactly("claude-test-1"); // deprecated models are left out unless pinned
        Map<String, Object> c = row("claude-test-1");
        assertThat(c.get("display_name")).isEqualTo("Claude Sonnet 5.5");
        assertThat(c.get("context_window_tokens")).isEqualTo(1_000_000);
        assertThat(c.get("max_output_tokens")).isEqualTo(64_000);
        assertThat(c.get("supports_native_json_schema")).isEqualTo(true);
        assertThat(c.get("supports_effort")).isEqualTo(true);
        assertThat(c.get("source")).isEqualTo("DISCOVERED");
        // priced from the bundled catalog by display name
        assertThat(registry.activePricing(((Number) c.get("id")).longValue()).orElseThrow().outputPricePerMtok()).isEqualByComparingTo("10");

        ProviderSync oai = of(r, "openai");
        assertThat(oai.status()).isEqualTo("OK");
        assertThat(oai.models()).containsExactly("gpt-6.2-sol", "acme-chat-1"); // embeddings / speech filtered, newest first
        assertThat(oai.priced()).isEqualTo(1);
        assertThat(row("acme-chat-1").get("context_window_tokens")).isEqualTo(64_000);

        // the API shows them as usable; a model without a price still runs (cost shows as not set)
        JsonNode models = doGet("consumer", "/api/models", 200);
        assertThat(models.findValuesAsText("modelIdentifier")).contains("claude-test-1", "gpt-6.2-sol", "acme-chat-1");
        long acme = ((Number) row("acme-chat-1").get("id")).longValue();
        JsonNode e = doPost("creator", "/api/experiments?wait=true",
                Map.of("userTemplate", "hello", "modelIds", List.of(acme), "outputFormat", "TEXT"), 202);
        assertThat(e.path("runs").get(0).path("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void modelsTheKeyNoLongerListsBecomeUnavailableAndAdminChoicesSurvive() throws Exception {
        discovery("sk-good", "sk-ant-good", null, null).sync();
        long sol = ((Number) row("gpt-6.2-sol").get("id")).longValue();
        long acme = ((Number) row("acme-chat-1").get("id")).longValue();
        doPatch("admin", "/api/models/" + acme, Map.of("enabled", false), 200);

        openAiModels.set(OPENAI_LIST.replace("{\"id\":\"gpt-6.2-sol\",\"object\":\"model\",\"created\":1790000000,\"owned_by\":\"openai\"},", ""));
        ProviderSync oai = of(discovery("sk-good", "sk-ant-good", null, null).sync(), "openai");
        assertThat(oai.markedUnavailable()).isEqualTo(1);
        assertThat(row("gpt-6.2-sol").get("available")).isEqualTo(false);
        assertThat(row("acme-chat-1").get("enabled")).isEqualTo(false); // a sync never re-enables what an admin switched off

        assertThat(doGet("consumer", "/api/models", 200).findValuesAsText("modelIdentifier")).doesNotContain("gpt-6.2-sol", "acme-chat-1");
        assertThat(doGet("admin", "/api/models?includeDisabled=true", 200).findValuesAsText("modelIdentifier")).contains("gpt-6.2-sol");
        JsonNode err = doPost("creator", "/api/experiments", Map.of("userTemplate", "x", "modelIds", List.of(sol)), 400);
        assertThat(err.path("message").asText()).contains("not offered by the current openai API key");

        // the fixture models an admin added by hand are never touched by a sync
        assertThat(row("gpt-6-luna").get("available")).isEqualTo(true);
    }

    @Test
    void pinnedModelsReplaceTheListAndAMissingOrRejectedKeyOffersNothing() {
        discovery("sk-good", "sk-ant-good", null, null).sync();

        var pinned = discovery("sk-good", "sk-ant-good", "acme-chat-1, not-listed", "claude-old-1").sync();
        ProviderSync oai = of(pinned, "openai");
        assertThat(oai.status()).isEqualTo("WARNING");
        assertThat(oai.message()).contains("not-listed");
        assertThat(row("acme-chat-1").get("source")).isEqualTo("CONFIGURED");
        assertThat(row("not-listed").get("available")).isEqualTo(true);
        assertThat(row("gpt-6.2-sol").get("available")).isEqualTo(false);
        // a pinned deprecated Anthropic model is found and keeps the provider's metadata
        assertThat(row("claude-old-1").get("source")).isEqualTo("CONFIGURED");
        assertThat(row("claude-test-1").get("available")).isEqualTo(false);

        var noAnthropicKey = discovery("sk-good", "", null, null).sync();
        assertThat(of(noAnthropicKey, "anthropic").status()).isEqualTo("NO_KEY");
        assertThat(row("claude-old-1").get("available")).isEqualTo(false);

        var badKey = discovery("sk-bad", "sk-ant-bad", null, null).sync();
        assertThat(of(badKey, "openai").status()).isEqualTo("ERROR");
        assertThat(of(badKey, "openai").message()).contains("rejected OPENAI_API_KEY");
        assertThat(of(badKey, "anthropic").message()).contains("rejected ANTHROPIC_API_KEY");
        assertThat(row("acme-chat-1").get("available")).isEqualTo(false);
    }

    @Test
    void syncEndpointIsAdminOnlyAndAutoModeIsDemoWithoutKeys() throws Exception {
        doPost("creator", "/api/models/sync", null, 403);
        JsonNode r = doPost("admin", "/api/models/sync", null, 200);
        // the test profile has no keys: nothing is offered and nothing is invented
        assertThat(r.path("providers").findValuesAsText("status")).containsOnly("NO_KEY");
        assertThat(doGet("consumer", "/api/models/sync", 200).path("providers").size()).isEqualTo(2);

        setMode("AUTO");
        JsonNode s = doGet("consumer", "/api/settings", 200);
        assertThat(s.path("configuredMode").asText()).isEqualTo("AUTO");
        assertThat(s.path("executionMode").asText()).isEqualTo("DEMO");

        // Model health check is admin-only and succeeds in DEMO mode
        doPost("creator", "/api/models/health-check", Map.of("disableFailing", false), 403);
        JsonNode hc = doPost("admin", "/api/models/health-check", Map.of("disableFailing", false), 200);
        assertThat(hc.path("executionMode").asText()).isEqualTo("DEMO");
        assertThat(hc.path("totalChecked").asInt()).isGreaterThanOrEqualTo(4);
        assertThat(hc.path("failingCount").asInt()).isZero();
    }

    @Test
    void concurrentPricingUpdatesSerializeWithoutConflict() throws Exception {
        long luna = modelId("gpt-6-luna");
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                final int n = i;
                futures.add(CompletableFuture.runAsync(() -> {
                    ready.countDown();
                    try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    registry.addPricing(luna, new ModelRegistryService.PricingCreate(
                            BigDecimal.valueOf(n), BigDecimal.valueOf(n + 1L), null, null, null, null, null, null, "concurrent-" + n));
                }, pool));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        List<Pricing> history = registry.pricingHistory(luna);
        assertThat(history).hasSize(5);
        assertThat(history.stream().filter(Pricing::active).count()).isEqualTo(1);
    }
}
