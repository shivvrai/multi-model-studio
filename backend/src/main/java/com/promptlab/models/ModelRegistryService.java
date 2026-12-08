package com.promptlab.models;

import com.promptlab.common.ApiException;
import com.promptlab.config.AppProperties;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

@Service
public class ModelRegistryService {
    private final JdbcClient jdbc;
    private final AppProperties props;

    public ModelRegistryService(JdbcClient jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    static final RowMapper<Pricing> PRICING = (rs, i) -> new Pricing(rs.getLong("id"), rs.getLong("model_id"), rs.getInt("version"),
            rs.getBigDecimal("input_price_per_mtok"), rs.getBigDecimal("output_price_per_mtok"),
            rs.getBigDecimal("cached_input_price_per_mtok"), (Integer) rs.getObject("long_context_threshold_tokens"),
            rs.getBigDecimal("long_input_price_per_mtok"), rs.getBigDecimal("long_output_price_per_mtok"),
            rs.getString("currency"), rs.getString("source_url"), rs.getObject("verified_on", LocalDate.class),
            rs.getString("notes"), rs.getBoolean("active"), rs.getObject("created_at", OffsetDateTime.class),
            rs.getString("price_source"));

    static final RowMapper<ModelInfo> MODEL = (rs, i) -> new ModelInfo(rs.getLong("id"), rs.getString("provider_code"),
            rs.getString("model_identifier"), rs.getString("display_name"), rs.getBoolean("supports_native_json_schema"),
            rs.getBoolean("supports_json_mode"), rs.getBoolean("supports_effort"), rs.getInt("context_window_tokens"),
            rs.getInt("max_output_tokens"), rs.getBoolean("enabled"), rs.getBoolean("available"), rs.getString("source"),
            rs.getObject("last_synced_at", OffsetDateTime.class), rs.getString("notes"), null);

    /** @param usableOnly only models an admin has enabled and the provider currently offers (what pickers show) */
    public List<ModelInfo> list(boolean usableOnly) {
        Map<Long, Pricing> prices = new HashMap<>();
        jdbc.sql("SELECT * FROM model_pricing WHERE active").query(PRICING).list().forEach(p -> prices.put(p.modelId(), p));
        return jdbc.sql("SELECT * FROM models " + (usableOnly ? "WHERE enabled AND available " : "") + "ORDER BY provider_code, id")
                .query(MODEL).list().stream().map(m -> m.withPricing(prices.get(m.id()))).toList();
    }

    public ModelInfo get(long id) {
        ModelInfo m = jdbc.sql("SELECT * FROM models WHERE id = ?").param(id).query(MODEL).optional()
                .orElseThrow(() -> ApiException.notFound("Model " + id));
        return m.withPricing(activePricing(id).orElse(null));
    }

    /** For runs: the model must exist, be enabled by an admin and be offered by the current API key. */
    public ModelInfo requireUsable(long id) {
        ModelInfo m = get(id);
        if (!m.enabled()) throw ApiException.badRequest("Model " + m.modelIdentifier() + " is disabled in the Model Registry");
        if (!m.available()) throw ApiException.badRequest("Model " + m.modelIdentifier()
                + " is not offered by the current " + m.providerCode() + " API key (check the key, then Model Registry > Refresh from API keys)");
        return m;
    }

    public Optional<Pricing> activePricing(long modelId) {
        return jdbc.sql("SELECT * FROM model_pricing WHERE model_id = ? AND active").param(modelId).query(PRICING).optional();
    }

    public List<Pricing> pricingHistory(long modelId) {
        return jdbc.sql("SELECT * FROM model_pricing WHERE model_id = ? ORDER BY version DESC").param(modelId).query(PRICING).list();
    }

    public record ModelUpsert(String providerCode, String modelIdentifier, String displayName, Boolean supportsNativeJsonSchema,
                              Boolean supportsJsonMode, Integer contextWindowTokens, Integer maxOutputTokens, Boolean enabled, String notes,
                              Boolean supportsEffort) {
        public ModelUpsert(String providerCode, String modelIdentifier, String displayName, Boolean supportsNativeJsonSchema,
                           Boolean supportsJsonMode, Integer contextWindowTokens, Integer maxOutputTokens, Boolean enabled, String notes) {
            this(providerCode, modelIdentifier, displayName, supportsNativeJsonSchema, supportsJsonMode, contextWindowTokens,
                    maxOutputTokens, enabled, notes, null);
        }
    }

    @Transactional
    public ModelInfo create(ModelUpsert r) {
        requireProvider(r.providerCode());
        if (r.modelIdentifier() == null || !r.modelIdentifier().trim().matches("^[A-Za-z0-9._:/@+-]{2,120}$"))
            throw ApiException.badRequest("modelIdentifier is required (letters, digits, . _ : / @ + -)");
        int ctx = Optional.ofNullable(r.contextWindowTokens()).orElse(128000);
        int maxOut = Optional.ofNullable(r.maxOutputTokens()).orElse(4096);
        validateTokenLimits(ctx, maxOut);
        boolean exists = jdbc.sql("SELECT count(*) FROM models WHERE provider_code = ? AND model_identifier = ?")
                .param(r.providerCode()).param(r.modelIdentifier().trim()).query(Long.class).single() > 0;
        if (exists) throw ApiException.conflict("Model " + r.modelIdentifier().trim() + " is already registered for " + r.providerCode());
        long id = jdbc.sql("""
                INSERT INTO models (provider_code, model_identifier, display_name, supports_native_json_schema, supports_json_mode,
                                    context_window_tokens, max_output_tokens, enabled, notes, supports_effort, source)
                VALUES (?,?,?,?,?,?,?,?,?,?,'MANUAL') RETURNING id""")
                .param(r.providerCode()).param(r.modelIdentifier().trim())
                .param(Optional.ofNullable(r.displayName()).filter(s -> !s.isBlank()).orElse(r.modelIdentifier()))
                .param(Boolean.TRUE.equals(r.supportsNativeJsonSchema())).param(Boolean.TRUE.equals(r.supportsJsonMode()))
                .param(ctx)
                .param(maxOut)
                .param(r.enabled() == null || r.enabled()).param(r.notes()).param(Boolean.TRUE.equals(r.supportsEffort()))
                .query(Long.class).single();
        return get(id);
    }

    @Transactional
    public ModelInfo update(long id, ModelUpsert r) {
        ModelInfo existing = get(id);
        int ctx = r.contextWindowTokens() != null ? r.contextWindowTokens() : existing.contextWindowTokens();
        int maxOut = r.maxOutputTokens() != null ? r.maxOutputTokens() : existing.maxOutputTokens();
        validateTokenLimits(ctx, maxOut);
        jdbc.sql("""
                UPDATE models SET display_name = COALESCE(?, display_name),
                  supports_native_json_schema = COALESCE(?, supports_native_json_schema),
                  supports_json_mode = COALESCE(?, supports_json_mode),
                  context_window_tokens = COALESCE(?, context_window_tokens),
                  max_output_tokens = COALESCE(?, max_output_tokens),
                  enabled = COALESCE(?, enabled), notes = COALESCE(?, notes), supports_effort = COALESCE(?, supports_effort)
                WHERE id = ?""")
                .param(r.displayName()).param(r.supportsNativeJsonSchema()).param(r.supportsJsonMode())
                .param(r.contextWindowTokens()).param(r.maxOutputTokens()).param(r.enabled()).param(r.notes()).param(r.supportsEffort()).param(id)
                .update();
        return get(id);
    }

    private static void validateTokenLimits(int contextWindow, int maxOutput) {
        if (contextWindow <= 0 || maxOutput <= 0) {
            throw ApiException.badRequest("Token limits must be positive");
        }
        if (maxOutput > contextWindow) {
            throw ApiException.badRequest("Max output tokens cannot exceed context window tokens");
        }
    }

    public record PricingCreate(BigDecimal inputPricePerMtok, BigDecimal outputPricePerMtok, BigDecimal cachedInputPricePerMtok,
                                Integer longContextThresholdTokens, BigDecimal longInputPricePerMtok, BigDecimal longOutputPricePerMtok,
                                String sourceUrl, LocalDate verifiedOn, String notes) {}

    /** Adds a new pricing version and makes it the active one. Old versions are kept for historical cost reproduction. */
    @Transactional
    public Pricing addPricing(long modelId, PricingCreate p) {
        return addPricing(modelId, p, "ADMIN");
    }

    @Transactional
    public Pricing addPricing(long modelId, PricingCreate p, String priceSource) {
        String source = switch (priceSource == null ? "ADMIN" : priceSource.toUpperCase(Locale.ROOT)) {
            case "CATALOG", "COMMUNITY", "ADMIN" -> priceSource.toUpperCase(Locale.ROOT);
            default -> "ADMIN";
        };
        jdbc.sql("SELECT id FROM models WHERE id = ? FOR UPDATE").param(modelId).query(Long.class).optional()
                .orElseThrow(() -> ApiException.notFound("Model " + modelId));
        if (p.inputPricePerMtok() == null || p.outputPricePerMtok() == null
                || p.inputPricePerMtok().signum() < 0 || p.outputPricePerMtok().signum() < 0)
            throw ApiException.badRequest("inputPricePerMtok and outputPricePerMtok are required and must be >= 0");
        boolean anyLong = p.longContextThresholdTokens() != null || p.longInputPricePerMtok() != null || p.longOutputPricePerMtok() != null;
        boolean allLong = p.longContextThresholdTokens() != null && p.longInputPricePerMtok() != null && p.longOutputPricePerMtok() != null;
        if (anyLong && !allLong) throw ApiException.badRequest("Long-context pricing needs threshold, input and output prices together");
        int next = jdbc.sql("SELECT COALESCE(MAX(version), 0) + 1 FROM model_pricing WHERE model_id = ?").param(modelId).query(Integer.class).single();
        jdbc.sql("UPDATE model_pricing SET active = FALSE WHERE model_id = ? AND active").param(modelId).update();
        jdbc.sql("""
                INSERT INTO model_pricing (model_id, version, input_price_per_mtok, output_price_per_mtok, cached_input_price_per_mtok,
                  long_context_threshold_tokens, long_input_price_per_mtok, long_output_price_per_mtok, source_url, verified_on, notes, active, price_source)
                VALUES (?,?,?,?,?,?,?,?,?,?,?, TRUE, ?)""")
                .param(modelId).param(next).param(p.inputPricePerMtok()).param(p.outputPricePerMtok()).param(p.cachedInputPricePerMtok())
                .param(p.longContextThresholdTokens()).param(p.longInputPricePerMtok()).param(p.longOutputPricePerMtok())
                .param(p.sourceUrl()).param(p.verifiedOn()).param(p.notes()).param(source).update();
        return activePricing(modelId).orElseThrow();
    }

    public List<Map<String, Object>> providers() {
        List<Map<String, Object>> rows = jdbc.sql("SELECT code, display_name, base_url, api_key_env_var, enabled, docs_url FROM providers ORDER BY code")
                .query().listOfRows();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            String code = (String) r.get("code");
            // report presence only; the key itself never leaves the backend
            m.put("credentialConfigured", props.hasKey(code));
            m.put("pinnedModels", props.pinnedModels(code));
            out.add(m);
        }
        return out;
    }

    @Transactional
    public void setProviderEnabled(String code, boolean enabled) {
        requireProvider(code);
        jdbc.sql("UPDATE providers SET enabled = ? WHERE code = ?").param(enabled).param(code).update();
    }

    public boolean providerEnabled(String code) {
        return jdbc.sql("SELECT enabled FROM providers WHERE code = ?").param(code).query(Boolean.class).optional().orElse(false);
    }

    private void requireProvider(String code) {
        boolean ok = code != null && jdbc.sql("SELECT count(*) FROM providers WHERE code = ?").param(code).query(Long.class).single() > 0;
        if (!ok) throw ApiException.badRequest("Unknown provider: " + code + " (supported: openai, anthropic)");
    }

}
