package com.promptlab.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalises Indian & standard numeric expressions (20k, 2.5 lakh, 2.5L, 1 cr, Rs 1,20,000, ₹20000) and periods
 * (pm/monthly -> MONTHLY, pa/yearly/LPA -> ANNUAL) without altering stored period semantics.
 */
public final class FinanceParser {
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1_000);
    private static final BigDecimal LAKH = BigDecimal.valueOf(100_000);
    private static final BigDecimal CRORE = BigDecimal.valueOf(10_000_000);
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);

    private static final Pattern AMOUNT = Pattern.compile(
            "(?i)(?:₹|rs\\.?|inr)?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(crores?|crs?|cr|lakhs?|lacs?|lpa|l|k|hazaar|hazar)?(?![a-z])");

    private FinanceParser() {}

    public static FinanceModels.FactValue parse(String raw, String defaultPeriod) {
        if (raw == null || raw.isBlank()) {
            return new FinanceModels.FactValue(null, null, normalizePeriod(defaultPeriod, raw), "");
        }
        String trimmed = raw.trim();
        String period = detectPeriod(trimmed, defaultPeriod);
        BigDecimal amount = parseAmount(trimmed);
        boolean hasCurrencyHint = trimmed.contains("₹")
                || trimmed.toLowerCase(Locale.ROOT).matches(".*(\\binr\\b|\\brs\\b|lakh|lac|crore|\\bcr\\b|\\blpa\\b|\\bhazaar\\b).*");
        String currency = amount != null && (hasCurrencyHint || !"NONE".equals(period)) ? "INR" : null;
        return new FinanceModels.FactValue(amount, currency, period, trimmed);
    }

    public static BigDecimal parseAmount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim();
        // Reject years / pure hyphenated dates (2024-25, 2026-12-08) from accidentally parsing as money amounts
        if (clean.matches("^\\d{4}-\\d{2}(-\\d{2})?$")) return null;
        Matcher m = AMOUNT.matcher(clean);
        while (m.find()) {
            String numStr = m.group(1).replace(",", "");
            if (numStr.isEmpty()) continue;
            BigDecimal base;
            try {
                base = new BigDecimal(numStr);
            } catch (NumberFormatException e) {
                continue;
            }
            String unit = m.group(2) == null ? "" : m.group(2).toLowerCase(Locale.ROOT);
            BigDecimal mult = switch (unit) {
                case "k", "hazaar", "hazar" -> THOUSAND;
                case "l", "lac", "lacs", "lakh", "lakhs", "lpa" -> LAKH;
                case "cr", "crs", "crore", "crores" -> CRORE;
                default -> BigDecimal.ONE;
            };
            return base.multiply(mult).stripTrailingZeros();
        }
        return null;
    }

    public static String detectPeriod(String raw, String fallback) {
        String lower = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        if (lower.matches(".*(\\bper month\\b|/month|/mo\\b|\\bmonthly\\b|\\ba month\\b|\\bp\\.?m\\.?\\b).*")) {
            return "MONTHLY";
        }
        if (lower.matches(".*(\\bper year\\b|\\bper annum\\b|/year|/yr\\b|\\byearly\\b|\\bannual(?:ly)?\\b|\\bp\\.?a\\.?\\b|\\blpa\\b).*")) {
            return "ANNUAL";
        }
        return normalizePeriod(fallback, raw);
    }

    private static String normalizePeriod(String p, String raw) {
        if (p == null || p.isBlank()) return "NONE";
        String u = p.trim().toUpperCase(Locale.ROOT);
        if (u.equals("MONTHLY") || u.equals("ANNUAL") || u.equals("NONE")) return u;
        return "NONE";
    }

    public static BigDecimal toAnnual(FinanceModels.FactValue v, String defaultPeriod) {
        if (v == null || v.amount() == null) return null;
        String p = v.period() != null && !"NONE".equals(v.period()) ? v.period() : normalizePeriod(defaultPeriod, null);
        if ("MONTHLY".equals(p)) return v.amount().multiply(MONTHS).setScale(2, RoundingMode.HALF_EVEN);
        return v.amount().setScale(2, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal toMonthly(FinanceModels.FactValue v, String defaultPeriod) {
        if (v == null || v.amount() == null) return null;
        String p = v.period() != null && !"NONE".equals(v.period()) ? v.period() : normalizePeriod(defaultPeriod, null);
        if ("ANNUAL".equals(p)) return v.amount().divide(MONTHS, 2, RoundingMode.HALF_EVEN);
        return v.amount().setScale(2, RoundingMode.HALF_EVEN);
    }

    public static String formatValue(FinanceModels.FactValue v) {
        if (v == null) return "";
        if (v.amount() != null) {
            String num = formatInrNumber(v.amount());
            String prefix = "INR".equals(v.currency()) ? "₹" : "";
            String suffix = switch (v.period() == null ? "NONE" : v.period()) {
                case "MONTHLY" -> "/month";
                case "ANNUAL" -> "/year";
                default -> "";
            };
            return prefix + num + suffix;
        }
        return v.text() == null ? "" : v.text();
    }

    /** Formats e.g. 120000 -> "1,20,000" using standard Indian digit grouping cleanly. */
    public static String formatInrNumber(BigDecimal amount) {
        if (amount == null) return "0";
        BigDecimal scaled = amount.stripTrailingZeros();
        String plain = scaled.scale() <= 0
                ? scaled.setScale(0, RoundingMode.HALF_EVEN).toPlainString()
                : scaled.setScale(Math.min(2, scaled.scale()), RoundingMode.HALF_EVEN).toPlainString();
        boolean neg = plain.startsWith("-");
        String unsigned = neg ? plain.substring(1) : plain;
        int dot = unsigned.indexOf('.');
        String intPart = dot >= 0 ? unsigned.substring(0, dot) : unsigned;
        String decPart = dot >= 0 ? unsigned.substring(dot) : "";
        if (intPart.length() <= 3) return plain;
        String lastThree = intPart.substring(intPart.length() - 3);
        String rest = intPart.substring(0, intPart.length() - 3);
        StringBuilder sb = new StringBuilder();
        while (rest.length() > 2) {
            sb.insert(0, "," + rest.substring(rest.length() - 2));
            rest = rest.substring(0, rest.length() - 2);
        }
        sb.insert(0, rest);
        return (neg ? "-" : "") + sb + "," + lastThree + decPart;
    }
}
