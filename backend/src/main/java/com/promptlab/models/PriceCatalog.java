package com.promptlab.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Official list prices bundled in resources/pricing/catalog.json. The catalog never creates a model: it only fills in the
 * price of a model that an API key lists and that has no price yet. Admins can always add a newer price version.
 */
@Component
public class PriceCatalog {
    public record Entry(String provider, List<String> ids, List<String> displayNames, BigDecimal input, BigDecimal cachedInput,
                        BigDecimal output, Integer longContextThresholdTokens, BigDecimal longInput, BigDecimal longOutput,
                        String source, LocalDate verifiedOn) {
        ModelRegistryService.PricingCreate toPricing() {
            return new ModelRegistryService.PricingCreate(input, output, cachedInput, longContextThresholdTokens, longInput, longOutput,
                    source, verifiedOn, "Filled in automatically from the bundled price catalog (standard tier)");
        }
    }

    private final List<Entry> entries;

    public PriceCatalog() {
        this(load());
    }

    PriceCatalog(List<Entry> entries) { this.entries = List.copyOf(entries); }

    public List<Entry> entries() { return entries; }

    /** Exact id, the id without a date suffix (claude-x-20250929, gpt-x-2025-08-07), or the provider's display name. */
    public Optional<Entry> find(String provider, String modelId, String displayName) {
        String id = modelId.toLowerCase(Locale.ROOT);
        String undated = stripDate(id);
        for (Entry e : entries) {
            if (!e.provider().equals(provider)) continue;
            if (e.ids().contains(id) || e.ids().contains(undated)) return Optional.of(e);
        }
        if (displayName != null) {
            for (Entry e : entries) {
                if (e.provider().equals(provider) && e.displayNames().stream().anyMatch(d -> d.equalsIgnoreCase(displayName.trim())))
                    return Optional.of(e);
            }
        }
        return Optional.empty();
    }

    static String stripDate(String id) {
        return id.replaceFirst("-(\\d{8}|\\d{4}-\\d{2}-\\d{2})$", "");
    }

    private static List<Entry> load() {
        try (InputStream in = new ClassPathResource("pricing/catalog.json").getInputStream()) {
            JsonNode root = Jsons.MAPPER.readTree(in);
            List<Entry> out = new ArrayList<>();
            for (JsonNode n : root.path("entries")) {
                out.add(new Entry(n.path("provider").asText(), strings(n.path("ids")), strings(n.path("displayNames")),
                        dec(n, "input"), dec(n, "cachedInput"), dec(n, "output"),
                        n.hasNonNull("longContextThresholdTokens") ? n.get("longContextThresholdTokens").asInt() : null,
                        dec(n, "longInput"), dec(n, "longOutput"), n.path("source").asText(null),
                        n.hasNonNull("verifiedOn") ? LocalDate.parse(n.get("verifiedOn").asText()) : null));
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("pricing/catalog.json could not be read", e);
        }
    }

    private static List<String> strings(JsonNode arr) {
        List<String> out = new ArrayList<>();
        arr.forEach(x -> out.add(x.asText().toLowerCase(Locale.ROOT)));
        return out;
    }

    private static BigDecimal dec(JsonNode n, String field) {
        return n.hasNonNull(field) ? new BigDecimal(n.get(field).asText()) : null;
    }
}
