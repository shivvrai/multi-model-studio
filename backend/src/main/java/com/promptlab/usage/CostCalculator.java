package com.promptlab.usage;

import com.promptlab.models.Pricing;
import com.promptlab.providers.TokenUsage;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * cost = uncached_input_tokens × input_rate + cached_input_tokens × cached_rate + output_tokens × output_rate
 * where rate = price_per_MTok / 1,000,000. With no cached tokens this is exactly
 * input_tokens × input_price_per_token + output_tokens × output_price_per_token.
 *
 * Billing modifiers handled: cached-input discount (when the provider reports cached tokens and a cached price is set)
 * and long-context tiers (e.g. Claude Haiku 5.5 prompts over 100K tokens). Not modelled: batch discounts, data-residency
 * multipliers, fast mode, cache-write premiums, server-tool fees. See docs/PRICING.md.
 */
public final class CostCalculator {
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    private static final MathContext MC = new MathContext(24, RoundingMode.HALF_UP);

    private CostCalculator() {}

    public record Cost(BigDecimal inputRatePerToken, BigDecimal outputRatePerToken, BigDecimal cachedRatePerToken,
                       boolean longContextApplied, BigDecimal inputCost, BigDecimal outputCost, BigDecimal totalCost) {}

    public static Cost calculate(Pricing p, TokenUsage u) {
        boolean longCtx = p.longContextThresholdTokens() != null && u.inputTokens() > p.longContextThresholdTokens();
        BigDecimal inPerM = longCtx ? p.longInputPricePerMtok() : p.inputPricePerMtok();
        BigDecimal outPerM = longCtx ? p.longOutputPricePerMtok() : p.outputPricePerMtok();
        BigDecimal inRate = inPerM.divide(MILLION, MC);
        BigDecimal outRate = outPerM.divide(MILLION, MC);
        BigDecimal cachedRate = null;
        int cached = Math.min(Math.max(0, u.cachedInputTokens()), u.inputTokens());
        if (p.cachedInputPricePerMtok() != null) {
            BigDecimal cachedPerM = p.cachedInputPricePerMtok();
            if (longCtx) {
                // keep the cached/base ratio when the long-context tier applies
                cachedPerM = p.inputPricePerMtok().signum() == 0 ? BigDecimal.ZERO
                        : cachedPerM.multiply(p.longInputPricePerMtok(), MC).divide(p.inputPricePerMtok(), MC);
            }
            cachedRate = cachedPerM.divide(MILLION, MC);
        } else {
            cached = 0; // no cached price configured: bill all input at the base rate
        }
        BigDecimal inputCost = inRate.multiply(BigDecimal.valueOf(u.inputTokens() - cached), MC);
        if (cached > 0) inputCost = inputCost.add(cachedRate.multiply(BigDecimal.valueOf(cached), MC), MC);
        BigDecimal outputCost = outRate.multiply(BigDecimal.valueOf(u.outputTokens()), MC);
        return new Cost(inRate, outRate, cachedRate, longCtx,
                inputCost.setScale(8, RoundingMode.HALF_UP), outputCost.setScale(8, RoundingMode.HALF_UP),
                inputCost.add(outputCost, MC).setScale(8, RoundingMode.HALF_UP));
    }
}
