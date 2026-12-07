package com.promptlab.models;

import com.anthropic.client.AnthropicClient;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.models.ModelListParams;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import com.promptlab.providers.AnthropicAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Registers models from the configured API keys. Nothing is hard-coded: for each provider with a key it asks the
 * provider's List Models endpoint what the key can use (or takes the ids pinned in OPENAI_MODELS / ANTHROPIC_MODELS),
 * upserts them, fills in a price from the bundled catalog when one is known, and marks models the key no longer offers
 * as unavailable. Admin choices (enabled flag, display name, prices) are never overwritten.
 */
@Service
public class ModelDiscoveryService {
    private static final Logger log = LoggerFactory.getLogger(ModelDiscoveryService.class);
    static final Duration TIMEOUT = Duration.ofSeconds(20);

    /** What a provider told us about one model. Null capability fields mean "not reported". */
    public record Found(String id, String displayName, Integer contextWindowTokens, Integer maxOutputTokens,
                        Boolean supportsNativeJsonSchema, Boolean supportsJsonMode, Boolean supportsEffort, long createdEpoch) {}

    public record ProviderSync(String provider, boolean keyConfigured, String status, String message, List<String> pinned,
                               int found, int added, int updated, int markedUnavailable, int priced, List<String> models) {}

    public record SyncResult(OffsetDateTime startedAt, OffsetDateTime finishedAt, List<ProviderSync> providers) {}

    /** Thrown by a lister when the key itself was rejected (as opposed to a network problem). */
    static final class KeyRejected extends RuntimeException {
        KeyRejected(String m) { super(m); }
    }

    interface Lister { List<Found> list() throws Exception; }

    private final JdbcClient jdbc;
    private final AppProperties props;
    private final ModelRegistryService registry;
    private final PriceCatalog catalog;
    private final PricingSource pricingSource;
    private final TransactionTemplate tx;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile SyncResult last;

    public ModelDiscoveryService(JdbcClient jdbc, AppProperties props, ModelRegistryService registry, PriceCatalog catalog,
                                 TransactionTemplate tx) {
        this(jdbc, props, registry, catalog, tx, null);
    }

    @Autowired
    public ModelDiscoveryService(JdbcClient jdbc, AppProperties props, ModelRegistryService registry, PriceCatalog catalog,
                                 TransactionTemplate tx, PricingSource pricingSource) {
        this.jdbc = jdbc;
        this.props = props;
        this.registry = registry;
        this.catalog = catalog;
        this.tx = tx;
        this.pricingSource = pricingSource;
    }

    public Optional<SyncResult> last() { return Optional.ofNullable(last); }

    public synchronized SyncResult sync() {
        OffsetDateTime start = OffsetDateTime.now();
        List<ProviderSync> out = new ArrayList<>();
        out.add(syncProvider("anthropic", this::listAnthropic));
        out.add(syncProvider("openai", this::listOpenAi));
        SyncResult r = new SyncResult(start, OffsetDateTime.now(), out);
        last = r;
        for (ProviderSync p : out) {
            log.info("Model sync {}: {} ({} models offered, {} added, {} marked unavailable)", p.provider(), p.status(),
                    p.found(), p.added(), p.markedUnavailable());
        }
        return r;
    }

    ProviderSync syncProvider(String provider, Lister lister) {
        List<String> pinned = props.pinnedModels(provider);
        if (!props.hasKey(provider)) {
            int gone = markUnavailableExcept(provider, Set.of());
            return new ProviderSync(provider, false, "NO_KEY", envVar(provider) + " is not set, so no " + provider + " models are offered",
                    pinned, 0, 0, 0, gone, 0, List.of());
        }
        List<Found> listed = null;
        String problem = null;
        boolean rejected = false;
        try {
            listed = lister.list();
        } catch (KeyRejected e) {
            rejected = true;
            problem = e.getMessage();
        } catch (Exception e) {
            problem = "Could not list " + provider + " models: " + e.getMessage();
        }

        List<Found> chosen;
        String status = "OK";
        String message;
        if (!pinned.isEmpty()) {
            // the user named the models: register exactly those, with whatever the listing says about them
            chosen = new ArrayList<>();
            List<String> notListed = new ArrayList<>();
            for (String id : pinned) {
                Optional<Found> match = listed == null ? Optional.empty() : findListed(listed, id);
                if (match.isEmpty() && listed != null) notListed.add(id);
                Found f = match.map(m -> new Found(id, m.displayName(), m.contextWindowTokens(), m.maxOutputTokens(),
                        m.supportsNativeJsonSchema(), m.supportsJsonMode(), m.supportsEffort(), m.createdEpoch()))
                        .orElseGet(() -> new Found(id, null, null, null, null, null, null, 0));
                chosen.add(f);
            }
            message = "Using the " + pinned.size() + " model(s) named in " + envVar(provider).replace("_API_KEY", "_MODELS");
            if (rejected) {
                status = "ERROR";
                message = problem + ". The pinned models are registered but calls will fail until the key works.";
            } else if (problem != null) {
                status = "WARNING";
                message += "; the model list could not be checked (" + problem + ")";
            } else if (!notListed.isEmpty()) {
                status = "WARNING";
                message += "; not in the key's model list: " + String.join(", ", notListed);
            }
        } else if (listed == null) {
            if (rejected) {
                int gone = markUnavailableExcept(provider, Set.of());
                return new ProviderSync(provider, true, "ERROR", problem, pinned, 0, 0, 0, gone, 0, List.of());
            }
            // a network problem says nothing about the key: leave the registry as it is
            return new ProviderSync(provider, true, "ERROR", problem, pinned, 0, 0, 0, 0, 0, List.of());
        } else {
            chosen = listed;
            message = listed.isEmpty() ? "The key works but lists no chat models" : "Registered every chat model the key lists";
            if (listed.isEmpty()) status = "WARNING";
        }
        String source = pinned.isEmpty() ? "DISCOVERED" : "CONFIGURED";
        int[] counts = new int[3]; // added, updated, priced
        List<String> ids = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            for (Found f : chosen) {
                Upserted u = upsert(provider, f, source);
                counts[u.added ? 0 : 1]++;
                if (u.priced) counts[2]++;
                ids.add(f.id());
            }
        });
        int gone = markUnavailableExcept(provider, new HashSet<>(ids));
        return new ProviderSync(provider, true, status, message, pinned, chosen.size(), counts[0], counts[1], gone, counts[2], ids);
    }

    private record Upserted(long id, boolean added, boolean priced) {}

    private Upserted upsert(String provider, Found f, String source) {
        Optional<Map<String, Object>> existing = jdbc.sql("SELECT id, source FROM models WHERE provider_code = ? AND model_identifier = ?")
                .param(provider).param(f.id()).query().listOfRows().stream().findFirst();
        Defaults d = defaults(provider, f.id());
        Optional<PricingSource.MappedEntry> community = pricingSource == null
                ? Optional.empty()
                : pricingSource.findBundled(provider, f.id(), f.displayName());
        Integer defaultCtx = community.map(PricingSource.MappedEntry::contextWindowTokens).orElse(d.context);
        Integer defaultMaxOut = community.map(PricingSource.MappedEntry::maxOutputTokens).orElse(d.maxOutput);
        if (defaultMaxOut != null && defaultCtx != null && defaultMaxOut > defaultCtx) defaultMaxOut = d.maxOutput;
        long id;
        boolean added;
        if (existing.isEmpty()) {
            id = jdbc.sql("""
                    INSERT INTO models (provider_code, model_identifier, display_name, supports_native_json_schema, supports_json_mode,
                                        supports_effort, context_window_tokens, max_output_tokens, enabled, available, source, last_synced_at, notes)
                    VALUES (?,?,?,?,?,?,?,?, TRUE, TRUE, ?, now(), ?) RETURNING id""")
                    .param(provider).param(f.id()).param(Optional.ofNullable(f.displayName()).filter(s -> !s.isBlank()).orElse(f.id()))
                    .param(Objects.requireNonNullElse(f.supportsNativeJsonSchema(), d.nativeSchema))
                    .param(Objects.requireNonNullElse(f.supportsJsonMode(), d.jsonMode))
                    .param(Objects.requireNonNullElse(f.supportsEffort(), false))
                    .param(Objects.requireNonNullElse(f.contextWindowTokens(), defaultCtx))
                    .param(Objects.requireNonNullElse(f.maxOutputTokens(), defaultMaxOut))
                    .param(source).param(d.note)
                    .query(Long.class).single();
            added = true;
        } else {
            id = ((Number) existing.get().get("id")).longValue();
            // only what the provider actually reported is refreshed; admin edits to everything else stay
            jdbc.sql("""
                    UPDATE models SET available = TRUE, last_synced_at = now(),
                      source = CASE WHEN source = 'MANUAL' THEN source ELSE ? END,
                      supports_native_json_schema = COALESCE(?, supports_native_json_schema),
                      supports_effort = COALESCE(?, supports_effort),
                      context_window_tokens = COALESCE(?, context_window_tokens),
                      max_output_tokens = COALESCE(?, max_output_tokens)
                    WHERE id = ?""")
                    .param(source).param(f.supportsNativeJsonSchema()).param(f.supportsEffort())
                    .param(f.contextWindowTokens()).param(f.maxOutputTokens()).param(id).update();
            added = false;
        }
        boolean priced = false;
        if (registry.activePricing(id).isEmpty()) {
            Optional<PriceCatalog.Entry> e = catalog.find(provider, f.id(), f.displayName());
            if (e.isPresent()) {
                registry.addPricing(id, e.get().toPricing(), "CATALOG");
                priced = true;
            } else if (community.isPresent()) {
                PricingSource.MappedEntry cm = community.get();
                registry.addPricing(id, new ModelRegistryService.PricingCreate(
                        cm.inputPricePerMtok(), cm.outputPricePerMtok(), cm.cachedInputPricePerMtok(),
                        cm.longContextThresholdTokens(), cm.longInputPricePerMtok(), cm.longOutputPricePerMtok(),
                        PricingSource.SOURCE_DOCS_URL, LocalDate.now(ZoneOffset.UTC),
                        "community source (LiteLLM: " + cm.key() + ")"), "COMMUNITY");
                priced = true;
            }
        }
        return new Upserted(id, added, priced);
    }

    private int markUnavailableExcept(String provider, Set<String> keep) {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT id, model_identifier FROM models
                WHERE provider_code = ? AND source IN ('DISCOVERED', 'CONFIGURED') AND available""").param(provider).query().listOfRows();
        int n = 0;
        for (Map<String, Object> r : rows) {
            if (keep.contains((String) r.get("model_identifier"))) continue;
            jdbc.sql("UPDATE models SET available = FALSE WHERE id = ?").param(((Number) r.get("id")).longValue()).update();
            n++;
        }
        return n;
    }

    static Optional<Found> findListed(List<Found> listed, String id) {
        for (Found f : listed) if (f.id().equals(id)) return Optional.of(f);
        for (Found f : listed) if (PriceCatalog.stripDate(f.id()).equals(id)) return Optional.of(f);
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Anthropic (official SDK, GET /v1/models)

    List<Found> listAnthropic() {
        AnthropicClient client = AnthropicAdapter.newClient(props, TIMEOUT);
        try {
            List<Found> out = new ArrayList<>();
            boolean pinned = !props.pinnedModels("anthropic").isEmpty();
            for (com.anthropic.models.models.ModelInfo m : client.models().list(ModelListParams.builder().limit(1000L).build()).autoPager()) {
                String lifecycle = safe(() -> m.lifecycle().asString(), "active");
                // without pins only current models are offered; a pinned deprecated model is still found
                if (!pinned && !"active".equalsIgnoreCase(lifecycle)) continue;
                Boolean schema = safe(() -> m.capabilities().map(c -> c.structuredOutputs().supported()).orElse(null), null);
                Boolean effort = safe(() -> m.capabilities().map(c -> c.effort().supported()).orElse(null), null);
                Integer ctx = safe(() -> m.maxInputTokens().map(Long::intValue).orElse(null), null);
                Integer maxOut = safe(() -> m.maxTokens().map(Long::intValue).orElse(null), null);
                long created = safe(() -> m.createdAt().toEpochSecond(), 0L);
                out.add(new Found(m.id(), safe(m::displayName, m.id()), ctx, maxOut, schema, false, effort, created));
            }
            return out;
        } catch (UnauthorizedException | PermissionDeniedException e) {
            throw new KeyRejected("Anthropic rejected ANTHROPIC_API_KEY (" + e.statusCode() + ")");
        } catch (AnthropicServiceException e) {
            throw new IllegalStateException("Anthropic answered " + e.statusCode() + ": " + e.getMessage(), e);
        } finally {
            client.close();
        }
    }

    // ------------------------------------------------------------------ OpenAI (GET {base}/models)

    List<Found> listOpenAi() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(props.openaiBase() + "/models"))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + props.openaiApiKey())
                .GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 401 || res.statusCode() == 403) {
            throw new KeyRejected("OpenAI rejected OPENAI_API_KEY (" + res.statusCode() + ")");
        }
        if (res.statusCode() >= 400) {
            throw new IllegalStateException("GET /models answered HTTP " + res.statusCode());
        }
        JsonNode data = Jsons.MAPPER.readTree(res.body()).path("data");
        boolean official = isOfficialOpenAi();
        Set<String> all = new HashSet<>();
        data.forEach(n -> all.add(n.path("id").asText()));
        boolean pinned = !props.pinnedModels("openai").isEmpty();
        List<Found> out = new ArrayList<>();
        for (JsonNode n : data) {
            String id = n.path("id").asText("");
            if (id.isBlank()) continue;
            // pins are matched against everything; otherwise only chat models (and no dated duplicate of an alias)
            if (!pinned && !isChatModel(id, official)) continue;
            if (!pinned && official && isSnapshotOf(id, all)) continue;
            Integer ctx = n.hasNonNull("context_length") ? Integer.valueOf(n.get("context_length").asInt())
                    : n.hasNonNull("context_window") ? Integer.valueOf(n.get("context_window").asInt()) : null;
            Integer maxOut = n.path("top_provider").hasNonNull("max_completion_tokens")
                    ? Integer.valueOf(n.path("top_provider").get("max_completion_tokens").asInt()) : null;
            String name = n.hasNonNull("name") ? n.get("name").asText()
                    : n.hasNonNull("display_name") ? n.get("display_name").asText() : null;
            out.add(new Found(id, name, ctx != null && ctx > 0 ? ctx : null, maxOut != null && maxOut > 0 ? maxOut : null,
                    null, null, null, n.path("created").asLong(0)));
        }
        out.sort(Comparator.comparingLong(Found::createdEpoch).reversed().thenComparing(Found::id));
        return out;
    }

    boolean isOfficialOpenAi() {
        return URI.create(props.openaiBase()).getHost() != null && URI.create(props.openaiBase()).getHost().endsWith("api.openai.com");
    }

    private static final List<String> NOT_CHAT = List.of("embedding", "tts", "whisper", "transcribe", "audio", "realtime", "image",
            "dall-e", "moderation", "search", "sora", "codex", "instruct", "computer-use", "deep-research", "babbage", "davinci",
            "rerank", "-pro");
    private static final Pattern OPENAI_CHAT = Pattern.compile("^(gpt-|chatgpt-|o\\d)");

    /** OpenAI lists every model type under one endpoint; only Chat Completions text models are useful here. */
    static boolean isChatModel(String id, boolean officialOpenAi) {
        String s = id.toLowerCase(Locale.ROOT);
        for (String bad : NOT_CHAT) {
            if (s.contains(bad)) return false;
        }
        // an OpenAI-compatible gateway may serve any vendor's models, so only the type filter applies there
        return !officialOpenAi || OPENAI_CHAT.matcher(s).find();
    }

    static boolean isSnapshotOf(String id, Set<String> all) {
        String base = PriceCatalog.stripDate(id);
        if (base.equals(id)) base = id.replaceFirst("-\\d{4}$", ""); // gpt-4-0613 style
        return !base.equals(id) && all.contains(base);
    }

    // ------------------------------------------------------------------ defaults for what a provider does not report

    private record Defaults(int context, int maxOutput, boolean nativeSchema, boolean jsonMode, String note) {}

    private Defaults defaults(String provider, String id) {
        if (provider.equals("anthropic")) {
            return new Defaults(200_000, 8_192, false, false,
                    "Registered from ANTHROPIC_API_KEY. Limits and structured-output support come from the Models API when it reports them.");
        }
        if (!isOfficialOpenAi()) {
            return new Defaults(128_000, 8_192, false, false,
                    "Registered from OPENAI_BASE_URL's model list. Limits are assumed; adjust them here if your gateway documents others.");
        }
        String s = id.toLowerCase(Locale.ROOT);
        boolean legacy = s.startsWith("gpt-3.5") || s.matches("^gpt-4(-\\d{4}.*|-turbo.*|-32k.*)?$");
        return new Defaults(128_000, 16_384, !legacy, true,
                "Registered from OPENAI_API_KEY. OpenAI's model list does not report limits, so 128K context / 16K output are assumed.");
    }

    private static String envVar(String provider) {
        return provider.equals("openai") ? "OPENAI_API_KEY" : "ANTHROPIC_API_KEY";
    }

    private interface Supplier<T> { T get() throws Exception; }

    private static <T> T safe(Supplier<T> s, T fallback) {
        try {
            T v = s.get();
            return v == null ? fallback : v;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Registers models once the app is up, so a freshly added key shows its models without any clicks. */
    @Component
    @Order(100)
    static class OnStartup implements ApplicationRunner {
        private final ModelDiscoveryService service;
        private final AppProperties props;

        OnStartup(ModelDiscoveryService service, AppProperties props) {
            this.service = service;
            this.props = props;
        }

        @Override
        public void run(ApplicationArguments args) {
            if (!props.modelSyncOnStartup()) return;
            try {
                service.sync();
            } catch (Exception e) {
                log.warn("Model sync on startup failed: {}", e.getMessage());
            }
        }
    }
}
