package com.promptlab.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks every number appearing in a Finance Ask answer against the user's ACTIVE facts, computed Java totals, and the
 * user's own messages (allowing unit/period conversions like 20k = 20,000 = 2.4 lakh/year and ±0.5% / ±1 rounding).
 */
public final class FinanceNumberVerifier {
    private static final Pattern NUMBER_TOKEN = Pattern.compile(
            "(?i)(?:[₹]|rs\\.?|inr)?\\s*\\d[\\d,]*(?:\\.\\d+)?(?:\\s*(?:crores?|crs?|cr|lakhs?|lacs?|lpa|l|k))?");
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000);
    private static final BigDecimal LAKH = BigDecimal.valueOf(100_000);
    private static final BigDecimal CRORE = BigDecimal.valueOf(10_000_000);

    private FinanceNumberVerifier() {}

    public static FinanceModels.VerificationReport verify(String answer,
                                                          List<FinanceModels.FinanceFact> facts,
                                                          List<FinanceModels.ComputedMetric> metrics,
                                                          List<String> userMessages) {
        if (answer == null || answer.isBlank()) {
            return new FinanceModels.VerificationReport(true, List.of());
        }
        Set<BigDecimal> allowed = new LinkedHashSet<>();
        if (facts != null) {
            for (FinanceModels.FinanceFact f : facts) {
                if (f.value() != null && f.value().amount() != null) {
                    addEquivalentForms(allowed, f.value().amount());
                }
            }
        }
        if (metrics != null) {
            for (FinanceModels.ComputedMetric m : metrics) {
                addEquivalentForms(allowed, m.annualAmount());
                addEquivalentForms(allowed, m.monthlyAmount());
            }
        }
        if (userMessages != null) {
            for (String um : userMessages) {
                if (um == null) continue;
                Matcher m = NUMBER_TOKEN.matcher(um);
                while (m.find()) {
                    BigDecimal v = FinanceParser.parseAmount(m.group());
                    if (v != null) addEquivalentForms(allowed, v);
                }
            }
        }

        // Ignore bracketed citations [M12]/[F12]/[C1], numbered list prefixes, tax section codes (80C/80D), and short day-month dates (8 Dec)
        String cleaned = answer
                .replaceAll("\\[(?:M|F|C)\\d+]", " ")
                .replaceAll("(?m)^\\s*\\d+\\.\\s+", " ")
                .replaceAll("(?i)\\b(?:section\\s+)?80[a-z0-9]*\\b", " ")
                .replaceAll("(?i)\\b\\d{1,2}\\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\\b", " ");
        List<String> unverified = new ArrayList<>();
        Matcher m = NUMBER_TOKEN.matcher(cleaned);
        while (m.find()) {
            String raw = m.group().trim();
            if (raw.matches("^12$")) continue; // month conversion factor 12 in step-by-step explanations
            if (raw.matches("^(19|20)\\d{2}$")) continue; // calendar years
            BigDecimal val = FinanceParser.parseAmount(raw);
            if (val == null) continue;
            if (!matchesAny(val, allowed) && !unverified.contains(raw)) {
                unverified.add(raw);
            }
        }
        return new FinanceModels.VerificationReport(unverified.isEmpty(), List.copyOf(unverified));
    }

    private static void addEquivalentForms(Set<BigDecimal> set, BigDecimal base) {
        if (base == null) return;
        set.add(base);
        set.add(base.multiply(TWELVE));
        set.add(base.divide(TWELVE, 4, RoundingMode.HALF_EVEN));
        set.add(base.divide(THOUSAND, 4, RoundingMode.HALF_EVEN));
        set.add(base.divide(LAKH, 4, RoundingMode.HALF_EVEN));
        set.add(base.divide(CRORE, 4, RoundingMode.HALF_EVEN));
        // Support comparing both monthly*12 vs annual/12 expressed in lakhs/crores
        BigDecimal annual = base.multiply(TWELVE);
        set.add(annual.divide(LAKH, 4, RoundingMode.HALF_EVEN));
        set.add(annual.divide(CRORE, 4, RoundingMode.HALF_EVEN));
    }

    private static boolean matchesAny(BigDecimal candidate, Set<BigDecimal> allowed) {
        for (BigDecimal a : allowed) {
            BigDecimal diff = candidate.subtract(a).abs();
            BigDecimal tol = a.abs().multiply(BigDecimal.valueOf(0.005)).max(BigDecimal.ONE);
            if (diff.compareTo(tol) <= 0) return true;
        }
        return false;
    }
}
