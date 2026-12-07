package com.promptlab.unit;

import com.promptlab.models.Pricing;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import com.promptlab.usage.CostCalculator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CostCalculatorTest {
    static Pricing pricing(String in, String out, String cached, Integer thr, String lin, String lout) {
        return new Pricing(1, 1, 1, new BigDecimal(in), new BigDecimal(out), cached == null ? null : new BigDecimal(cached), thr,
                lin == null ? null : new BigDecimal(lin), lout == null ? null : new BigDecimal(lout), "USD", null, null, null, true, null);
    }

    @Test
    void appliesTheAssignmentFormula() {
        // 1,000 input × $2/MTok + 500 output × $10/MTok = 0.002 + 0.005
        CostCalculator.Cost c = CostCalculator.calculate(pricing("2.00", "10.00", null, null, null, null),
                new TokenUsage(1000, 500, 0, 0, UsageSource.PROVIDER));
        assertThat(c.inputCost()).isEqualByComparingTo("0.002");
        assertThat(c.outputCost()).isEqualByComparingTo("0.005");
        assertThat(c.totalCost()).isEqualByComparingTo("0.007");
        assertThat(c.inputRatePerToken()).isEqualByComparingTo("0.000002");
        assertThat(c.longContextApplied()).isFalse();
    }

    @Test
    void usesLongContextTierAboveThreshold() {
        Pricing haiku = pricing("0.10", "0.50", "0.01", 100_000, "0.50", "2.50");
        CostCalculator.Cost small = CostCalculator.calculate(haiku, new TokenUsage(100_000, 1_000, 0, 0, UsageSource.PROVIDER));
        CostCalculator.Cost big = CostCalculator.calculate(haiku, new TokenUsage(100_001, 1_000, 0, 0, UsageSource.PROVIDER));
        assertThat(small.longContextApplied()).isFalse();
        assertThat(small.totalCost()).isEqualByComparingTo("0.0105");          // 0.01 + 0.0005
        assertThat(big.longContextApplied()).isTrue();
        assertThat(big.totalCost()).isEqualByComparingTo("0.0525005");         // 100001×0.5e-6 + 1000×2.5e-6
    }

    @Test
    void billsCachedInputAtTheCachedRateWhenConfigured() {
        CostCalculator.Cost c = CostCalculator.calculate(pricing("1.00", "2.00", "0.10", null, null, null),
                new TokenUsage(1_000_000, 0, 400_000, 0, UsageSource.PROVIDER));
        assertThat(c.inputCost()).isEqualByComparingTo("0.64"); // 600k × $1 + 400k × $0.10
        CostCalculator.Cost noCachedPrice = CostCalculator.calculate(pricing("1.00", "2.00", null, null, null, null),
                new TokenUsage(1_000_000, 0, 400_000, 0, UsageSource.PROVIDER));
        assertThat(noCachedPrice.inputCost()).isEqualByComparingTo("1.00");
    }

    @Test
    void zeroUsageCostsNothing() {
        assertThat(CostCalculator.calculate(pricing("5", "25", null, null, null, null), new TokenUsage(0, 0, 0, 0, UsageSource.DEMO))
                .totalCost()).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
