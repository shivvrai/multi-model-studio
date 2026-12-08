package com.promptlab.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Community pricing and token-limit catalog backed by LiteLLM's {@code model_prices_and_context_window.json}.
 * Bundles an offline snapshot on the classpath and lets admins preview + import live updates from GitHub without
 * overwriting admin-entered prices unless explicitly requested.
 */
@Service
public class PricingSource {
    private static final Logger log = LoggerFactory.getLogger(PricingSource.class);

    public static final String DEFAULT_REMOTE_URL =
            "https://raw.githubusercontent.com/BerriAI/litellm/main/model_prices_and_context_window.json";
    public static final String BUNDLED_RESOURCE = "pricing/model_prices_and_context_window.json";
    public static final String SOURCE_DOCS_URL =
            "https://github.com/BerriAI/litellm/blob/main/model_prices_and_context_window.json";
    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000L);
    private static final int LONG_CONTEXT_THRESHOLD = 200_000;
    private static final Set<String> NON_CHAT_MODES = Set.of(
            "embedding", "image_generation", "audio_transcription", "audio_speech",
            "moderation", "rerank", "video_generation", "ocr");
    private static final Set<String> CANONICAL_PROVIDERS = Set.of(
            "openai", "anthropic", "gemini", "google", "google_ai_studio", "vertex_ai",
            "xai", "deepseek", "mistral", "groq", "together_ai");
    private static final List<String> KNOWN_PREFIXES = List.of(
            "models/", "gemini/", "openai/", "anthropic/", "google/");

    public record MappedEntry(
            String key,
            String litellmProvider,
            BigDecimal inputPricePerMtok,
            BigDecimal outputPricePerMtok,
            BigDecimal cachedInputPricePerMtok,
            Integer contextWindowTokens,
            Integer maxOutputTokens,
            Integer longContextThresholdTokens,
            BigDecimal longInputPricePerMtok,
            BigDecimal longOutputPricePerMtok) {}

    public record PricingSnapshot(
            BigDecimal inputPricePerMtok,
            BigDecimal outputPricePerMtok,
            BigDecimal cachedInputPricePerMtok,
            Integer contextWindowTokens,
            Integer maxOutputTokens,
            Integer longContextThresholdTokens,
            BigDecimal longInputPricePerMtok,
            BigDecimal longOutputPricePerMtok,
            String priceSource,
            LocalDate verifiedOn,
            Integer version) {}

    public record PreviewItem(
            long modelId,
            String providerCode,
            String modelIdentifier,
            String displayName,
            String action,
            boolean adminEntered,
            boolean limitsDiffer,
            String matchedKey,
            String matchedProvider,
            PricingSnapshot current,
            PricingSnapshot imported) {}

    public record PreviewResult(
            String sourceMode,
            String sourceUrl,
            String warning,
            LocalDate verifiedOn,
            int catalogSize,
            List<PreviewItem> items) {}

    public record ImportRequest(Boolean overwriteAdmin, Boolean useRemote, List<Long> modelIds) {}
    public record PreviewRequest(Boolean refreshRemote) {}

    public record ImportResult(
            String sourceMode,
            LocalDate verifiedOn,
            int updatedCount,
            int skippedAdminCount,
            int unchangedCount,
            int unmatchedCount,
            List<PreviewItem> items) {}

    private record LoadedCatalog(Map<String, MappedEntry> entries, String mode, String warning, LocalDate verifiedOn) {}

    private final ModelRegistryService registry;
    private final JdbcClient jdbc;
    private final String remoteUrl;
    private final HttpClient http;
    private final Map<String, MappedEntry> bundled;
    private volatile Map<String, MappedEntry> cachedRemote;
    private volatile LocalDate cachedRemoteDate;

    @Autowired
    public PricingSource(
            ModelRegistryService registry,
            JdbcClient jdbc,
            @Value("${promptlab.litellm-pricing-url:" + DEFAULT_REMOTE_URL + "}") String remoteUrl) {
        this(registry, jdbc, remoteUrl, Duration.ofSeconds(20));
    }

    PricingSource(ModelRegistryService registry, JdbcClient jdbc, String remoteUrl, Duration timeout) {
        this.registry = registry;
        this.jdbc = jdbc;
        this.remoteUrl = remoteUrl;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.bundled = loadBundled();
    }

    public int bundledSize() { return bundled.size(); }

    public Optional<MappedEntry> findBundled(String providerCode, String modelIdentifier, String displayName) {
        return find(bundled, providerCode, modelIdentifier, displayName);
    }

    public PreviewResult preview(boolean refreshRemote) {
        LoadedCatalog loaded = resolveCatalog(refreshRemote);
        List<ModelInfo> allModels = registry.list(false);
        List<PreviewItem> items = buildPreviewItems(allModels, loaded.entries(), loaded.verifiedOn());
        return new PreviewResult(loaded.mode(), remoteUrl, loaded.warning(), loaded.verifiedOn(), loaded.entries().size(), items);
    }

    @Transactional
    public ImportResult applyImport(ImportRequest req) {
        boolean overwriteAdmin = req != null && Boolean.TRUE.equals(req.overwriteAdmin());
        boolean useRemote = req == null || !Boolean.FALSE.equals(req.useRemote());
        LoadedCatalog loaded = resolveCatalog(useRemote && cachedRemote == null);
        Set<Long> filter = req != null && req.modelIds() != null && !req.modelIds().isEmpty()
                ? new HashSet<>(req.modelIds())
                : null;

        List<ModelInfo> allModels = registry.list(false);
        List<PreviewItem> resultItems = new ArrayList<>();
        int updated = 0, skippedAdmin = 0, unchanged = 0, unmatched = 0;

        for (ModelInfo m : allModels) {
            if (filter != null && !filter.contains(m.id())) continue;
            Optional<MappedEntry> matchOpt = find(loaded.entries(), m.providerCode(), m.modelIdentifier(), m.displayName());
            Pricing active = m.activePricing();
            boolean adminEntered = active != null && "ADMIN".equalsIgnoreCase(active.priceSource());

            if (matchOpt.isEmpty()) {
                unmatched++;
                resultItems.add(toPreviewItem(m, null, "UNMATCHED", adminEntered, false, null, loaded.verifiedOn()));
                continue;
            }

            MappedEntry match = matchOpt.get();
            PricingSnapshot imported = toImportedSnapshot(m, match, loaded.verifiedOn());
            boolean priceDiff = pricesDiffer(active, imported);
            boolean limitDiff = limitsDiffer(m, imported);

            if (adminEntered && !overwriteAdmin) {
                skippedAdmin++;
                resultItems.add(toPreviewItem(m, match, "PROTECTED_ADMIN", true, limitDiff, imported, loaded.verifiedOn()));
                continue;
            }

            if (!priceDiff && !limitDiff && !(adminEntered && overwriteAdmin)) {
                unchanged++;
                resultItems.add(toPreviewItem(m, match, "UNCHANGED", adminEntered, false, imported, loaded.verifiedOn()));
                continue;
            }

            if (priceDiff || (adminEntered && overwriteAdmin)) {
                ModelRegistryService.PricingCreate create = new ModelRegistryService.PricingCreate(
                        imported.inputPricePerMtok(),
                        imported.outputPricePerMtok(),
                        imported.cachedInputPricePerMtok(),
                        imported.longContextThresholdTokens(),
                        imported.longInputPricePerMtok(),
                        imported.longOutputPricePerMtok(),
                        SOURCE_DOCS_URL,
                        loaded.verifiedOn(),
                        "community source (LiteLLM: " + match.key() + ")"
                );
                registry.addPricing(m.id(), create, "COMMUNITY");
            }
            if (limitDiff) {
                int newCtx = imported.contextWindowTokens() != null ? imported.contextWindowTokens() : m.contextWindowTokens();
                int newMaxOut = imported.maxOutputTokens() != null ? imported.maxOutputTokens() : m.maxOutputTokens();
                if (newMaxOut > newCtx) newMaxOut = Math.min(m.maxOutputTokens(), newCtx);
                if (newCtx > 0 && newMaxOut > 0 && newMaxOut <= newCtx) {
                    jdbc.sql("UPDATE models SET context_window_tokens = ?, max_output_tokens = ? WHERE id = ?")
                            .param(newCtx).param(newMaxOut).param(m.id()).update();
                }
            }
            updated++;
            resultItems.add(toPreviewItem(m, match, active == null ? "CREATE" : "UPDATE", adminEntered, limitDiff, imported, loaded.verifiedOn()));
        }

        return new ImportResult(loaded.mode(), loaded.verifiedOn(), updated, skippedAdmin, unchanged, unmatched, resultItems);
    }

    private LoadedCatalog resolveCatalog(boolean fetchRemote) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (fetchRemote && remoteUrl != null && !remoteUrl.isBlank()) {
            try {
                Map<String, MappedEntry> downloaded = fetchRemoteCatalog();
                this.cachedRemote = downloaded;
                this.cachedRemoteDate = today;
                return new LoadedCatalog(downloaded, "REMOTE", null, today);
            } catch (Exception e) {
                log.warn("Could not refresh LiteLLM pricing from {}: {}", remoteUrl, e.getMessage());
                if (cachedRemote != null) {
                    return new LoadedCatalog(cachedRemote, "BUNDLED_FALLBACK",
                            "Could not download latest prices (" + e.getMessage() + "); using previously fetched snapshot.",
                            cachedRemoteDate != null ? cachedRemoteDate : today);
                }
                return new LoadedCatalog(bundled, "BUNDLED_FALLBACK",
                        "Could not download latest prices (" + e.getMessage() + "); showing bundled snapshot.",
                        today);
            }
        }
        if (cachedRemote != null) {
            return new LoadedCatalog(cachedRemote, "REMOTE", null, cachedRemoteDate != null ? cachedRemoteDate : today);
        }
        return new LoadedCatalog(bundled, "BUNDLED", null, today);
    }

    private Map<String, MappedEntry> fetchRemoteCatalog() throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(remoteUrl))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IOException("HTTP " + res.statusCode());
        }
        return parseJson(new ByteArrayInputStream(res.body()));
    }

    private static Map<String, MappedEntry> loadBundled() {
        try (InputStream in = new ClassPathResource(BUNDLED_RESOURCE).getInputStream()) {
            return parseJson(in);
        } catch (IOException e) {
            throw new UncheckedIOException(BUNDLED_RESOURCE + " could not be read", e);
        }
    }

    static Map<String, MappedEntry> parseJson(InputStream in) throws IOException {
        JsonNode root = Jsons.MAPPER.readTree(in);
        if (root == null || !root.isObject()) return Map.of();
        Map<String, MappedEntry> out = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            JsonNode n = entry.getValue();
            if ("sample_spec".equals(key) || !n.isObject()) continue;
            String mode = n.path("mode").asText("");
            if (!mode.isEmpty() && NON_CHAT_MODES.contains(mode.toLowerCase(Locale.ROOT))) continue;

            BigDecimal inp = toMtok(n.get("input_cost_per_token"));
            BigDecimal outp = toMtok(n.get("output_cost_per_token"));
            if (inp == null || outp == null || inp.signum() < 0 || outp.signum() < 0) continue;

            BigDecimal cached = toMtok(n.get("cache_read_input_token_cost"));
            if (cached != null && cached.signum() < 0) cached = null;

            Integer maxIn = positiveInt(n.get("max_input_tokens"));
            Integer maxOut = positiveInt(n.get("max_output_tokens"));
            Integer legacyMax = positiveInt(n.get("max_tokens"));
            if (maxIn == null && legacyMax != null) maxIn = legacyMax;
            if (maxOut == null && legacyMax != null && (maxIn == null || legacyMax <= maxIn)) maxOut = legacyMax;

            BigDecimal longIn = toMtok(n.get("input_cost_per_token_above_200k_tokens"));
            BigDecimal longOut = toMtok(n.get("output_cost_per_token_above_200k_tokens"));
            Integer threshold = null;
            if (longIn != null && longOut != null && longIn.signum() >= 0 && longOut.signum() >= 0) {
                threshold = LONG_CONTEXT_THRESHOLD;
            } else {
                longIn = null;
                longOut = null;
            }

            String provider = n.path("litellm_provider").asText("").trim().toLowerCase(Locale.ROOT);
            out.put(key, new MappedEntry(key, provider, inp, outp, cached, maxIn, maxOut, threshold, longIn, longOut));
        }
        return Collections.unmodifiableMap(out);
    }

    public static Optional<MappedEntry> find(Map<String, MappedEntry> catalog, String providerCode,
                                             String modelIdentifier, String displayName) {
        if (catalog == null || catalog.isEmpty() || modelIdentifier == null || modelIdentifier.isBlank()) {
            return Optional.empty();
        }
        String raw = modelIdentifier.trim().toLowerCase(Locale.ROOT);
        String bare = stripPrefixes(raw);
        String bareNoDate = PriceCatalog.stripDate(bare);
        String prov = providerCode == null ? "" : providerCode.trim().toLowerCase(Locale.ROOT);
        boolean geminiLike = raw.startsWith("models/gemini") || raw.startsWith("gemini/")
                || bare.startsWith("gemini") || bare.startsWith("gemma");

        List<String> candidates = new ArrayList<>();
        candidates.add(raw);
        if (!bare.equals(raw)) candidates.add(bare);
        if (geminiLike) {
            candidates.add("gemini/" + bare);
            candidates.add("gemini/" + bareNoDate);
        }
        if (!prov.isEmpty()) {
            candidates.add(prov + "/" + bare);
            candidates.add(prov + "/" + bareNoDate);
        }
        candidates.add(bare);
        candidates.add(bareNoDate);
        if (!geminiLike) {
            candidates.add("openai/" + bare);
            candidates.add("anthropic/" + bare);
            candidates.add("openai/" + bareNoDate);
            candidates.add("anthropic/" + bareNoDate);
        }

        for (String c : candidates) {
            MappedEntry hit = catalog.get(c);
            if (hit != null && isProviderCompatible(hit, prov, geminiLike, raw.equals(c))) {
                return Optional.of(hit);
            }
        }

        // Fallback scan: match normalized suffix among canonical LiteLLM providers (ignore reseller variants)
        MappedEntry best = null;
        int bestScore = -1;
        for (MappedEntry e : catalog.values()) {
            if (!CANONICAL_PROVIDERS.contains(e.litellmProvider())) continue;
            if (!isProviderCompatible(e, prov, geminiLike, false)) continue;
            String keyBare = stripPrefixes(e.key().toLowerCase(Locale.ROOT));
            String keyNoDate = PriceCatalog.stripDate(keyBare);
            int score = -1;
            if (keyBare.equals(bare)) score = 3;
            else if (keyNoDate.equals(bareNoDate)) score = 2;
            else if (displayName != null && !displayName.isBlank()) {
                String dn = displayName.trim().toLowerCase(Locale.ROOT).replace(' ', '-');
                if (keyBare.equals(dn) || keyNoDate.equals(PriceCatalog.stripDate(dn))) score = 1;
            }
            if (score > bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return Optional.ofNullable(best);
    }

    static String stripPrefixes(String id) {
        String s = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String prefix : KNOWN_PREFIXES) {
                if (s.startsWith(prefix)) {
                    s = s.substring(prefix.length());
                    changed = true;
                }
            }
        }
        return s;
    }

    private static boolean isProviderCompatible(MappedEntry entry, String promptLabProvider, boolean geminiLike, boolean exactRawKey) {
        if (exactRawKey) return true;
        String lp = entry.litellmProvider();
        if (lp.isEmpty()) return true;
        if (geminiLike) return lp.contains("gemini") || lp.contains("google") || lp.contains("vertex");
        if ("anthropic".equals(promptLabProvider)) return "anthropic".equals(lp);
        if ("openai".equals(promptLabProvider)) {
            // OpenAI-compatible gateways sometimes host OpenAI, Gemini, or other providers; avoid cross-matching anthropic IDs unless explicit
            return !"anthropic".equals(lp) && CANONICAL_PROVIDERS.contains(lp);
        }
        return CANONICAL_PROVIDERS.contains(lp);
    }

    private static List<PreviewItem> buildPreviewItems(List<ModelInfo> models, Map<String, MappedEntry> catalog, LocalDate verifiedOn) {
        List<PreviewItem> items = new ArrayList<>();
        for (ModelInfo m : models) {
            Pricing active = m.activePricing();
            boolean adminEntered = active != null && "ADMIN".equalsIgnoreCase(active.priceSource());
            Optional<MappedEntry> matchOpt = find(catalog, m.providerCode(), m.modelIdentifier(), m.displayName());
            if (matchOpt.isEmpty()) {
                items.add(toPreviewItem(m, null, "UNMATCHED", adminEntered, false, null, verifiedOn));
                continue;
            }
            MappedEntry match = matchOpt.get();
            PricingSnapshot imported = toImportedSnapshot(m, match, verifiedOn);
            boolean priceDiff = pricesDiffer(active, imported);
            boolean limitDiff = limitsDiffer(m, imported);
            String action;
            if (adminEntered) action = "PROTECTED_ADMIN";
            else if (active == null) action = "CREATE";
            else if (priceDiff || limitDiff) action = "UPDATE";
            else action = "UNCHANGED";
            items.add(toPreviewItem(m, match, action, adminEntered, limitDiff, imported, verifiedOn));
        }
        return items;
    }

    private static PreviewItem toPreviewItem(ModelInfo m, MappedEntry match, String action, boolean adminEntered,
                                             boolean limitsDiffer, PricingSnapshot imported, LocalDate verifiedOn) {
        Pricing active = m.activePricing();
        PricingSnapshot current = new PricingSnapshot(
                active == null ? null : active.inputPricePerMtok(),
                active == null ? null : active.outputPricePerMtok(),
                active == null ? null : active.cachedInputPricePerMtok(),
                m.contextWindowTokens(),
                m.maxOutputTokens(),
                active == null ? null : active.longContextThresholdTokens(),
                active == null ? null : active.longInputPricePerMtok(),
                active == null ? null : active.longOutputPricePerMtok(),
                active == null ? null : active.priceSource(),
                active == null ? null : active.verifiedOn(),
                active == null ? null : active.version()
        );
        return new PreviewItem(
                m.id(), m.providerCode(), m.modelIdentifier(), m.displayName(),
                action, adminEntered, limitsDiffer,
                match == null ? null : match.key(),
                match == null ? null : match.litellmProvider(),
                current, imported);
    }

    private static PricingSnapshot toImportedSnapshot(ModelInfo m, MappedEntry match, LocalDate verifiedOn) {
        int ctx = match.contextWindowTokens() != null ? match.contextWindowTokens() : m.contextWindowTokens();
        int maxOut = match.maxOutputTokens() != null ? match.maxOutputTokens() : m.maxOutputTokens();
        if (maxOut > ctx) maxOut = Math.min(m.maxOutputTokens(), ctx);
        return new PricingSnapshot(
                match.inputPricePerMtok(),
                match.outputPricePerMtok(),
                match.cachedInputPricePerMtok(),
                ctx,
                maxOut,
                match.longContextThresholdTokens(),
                match.longInputPricePerMtok(),
                match.longOutputPricePerMtok(),
                "COMMUNITY",
                verifiedOn,
                m.activePricing() == null ? 1 : m.activePricing().version() + 1
        );
    }

    private static boolean pricesDiffer(Pricing active, PricingSnapshot imported) {
        if (active == null) return true;
        return !eqNum(active.inputPricePerMtok(), imported.inputPricePerMtok())
                || !eqNum(active.outputPricePerMtok(), imported.outputPricePerMtok())
                || !eqNum(active.cachedInputPricePerMtok(), imported.cachedInputPricePerMtok())
                || !Objects.equals(active.longContextThresholdTokens(), imported.longContextThresholdTokens())
                || !eqNum(active.longInputPricePerMtok(), imported.longInputPricePerMtok())
                || !eqNum(active.longOutputPricePerMtok(), imported.longOutputPricePerMtok());
    }

    private static boolean limitsDiffer(ModelInfo m, PricingSnapshot imported) {
        return (imported.contextWindowTokens() != null && m.contextWindowTokens() != imported.contextWindowTokens())
                || (imported.maxOutputTokens() != null && m.maxOutputTokens() != imported.maxOutputTokens());
    }

    private static boolean eqNum(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.compareTo(b) == 0;
    }

    private static BigDecimal toMtok(JsonNode node) {
        if (node == null || !node.isNumber()) return null;
        return node.decimalValue().multiply(ONE_MILLION).setScale(6, RoundingMode.HALF_UP);
    }

    private static Integer positiveInt(JsonNode node) {
        if (node == null || !node.canConvertToInt()) return null;
        int v = node.asInt();
        return v > 0 ? v : null;
    }
}
