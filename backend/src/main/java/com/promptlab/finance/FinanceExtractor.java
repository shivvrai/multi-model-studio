package com.promptlab.finance;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic rule-based + synonym extractor for DEMO mode (plus pre-filter & reconciliation rules shared with LIVE).
 */
public final class FinanceExtractor {
    private static final Pattern CORRECTION_CUE = Pattern.compile("(?i)\\b(actually|now|changed|not anymore|instead|updated|revised|increased to|reduced to)\\b");
    private static final Pattern HEDGE_CUE = Pattern.compile("(?i)\\b(around|approx|approximately|roughly|maybe|probably|perhaps|i think|about)\\b|~");
    private static final Pattern HAS_NUMBER = Pattern.compile("\\d");
    private static final Pattern REGIME = Pattern.compile("(?i)\\b(old|new)\\s*(?:tax\\s*)?regime\\b");
    private static final Pattern EMPLOYER = Pattern.compile("(?i)(?:work\\s+(?:at|for)|employer\\s*(?:is|:)|joined)\\s+([A-Z][A-Za-z0-9 &.,'-]{2,50})");
    private static final Pattern DEPENDENTS = Pattern.compile("(?i)\\b(\\d+)\\s+(kids?|children|dependents?)\\b");
    private static final Pattern PLANNED = Pattern.compile("(?i)\\bplanning\\s+to\\s+(?:buy|save\\s+for|get)\\s+(?:a\\s+)?([A-Za-z0-9 ]{3,45})");

    public enum ReconcileOutcome { SKIP, ADD, UPDATE }

    public record Candidate(String fieldKey, String rawValue, FinanceModels.FactValue value,
                            double confidence, String quote) {}

    private FinanceExtractor() {}

    public static boolean shouldRunExtractor(String message, List<FinanceModels.FinanceField> catalogue) {
        if (message == null || message.isBlank()) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        if (FinanceSafetyFilter.containsSecret(message)) return true; // let pipeline emit safety warning without saving
        if (HAS_NUMBER.matcher(message).find() || CORRECTION_CUE.matcher(message).find()) return true;
        if (catalogue != null) {
            for (FinanceModels.FinanceField f : catalogue) {
                if (lower.contains(f.label().toLowerCase(Locale.ROOT)) || lower.contains(f.key().replace('_', ' '))) {
                    return true;
                }
                for (String syn : f.synonyms()) {
                    if (syn != null && !syn.isBlank() && lower.contains(syn.toLowerCase(Locale.ROOT))) return true;
                }
            }
        }
        return DEPENDENTS.matcher(message).find() || PLANNED.matcher(message).find() || REGIME.matcher(message).find();
    }

    public static List<Candidate> extractDeterministic(String message, List<FinanceModels.FinanceField> catalogue) {
        if (message == null || message.isBlank()) return List.of();
        Map<String, FinanceModels.FinanceField> fieldByKey = new LinkedHashMap<>();
        for (FinanceModels.FinanceField f : catalogue) fieldByKey.put(f.key(), f);

        Map<String, Candidate> found = new LinkedHashMap<>();
        String[] clauses = message.split("[;\\n.]+|\\band\\b(?=(?:.*\\d))");
        for (String rawClause : clauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty()) continue;
            String maskedClause = FinanceSafetyFilter.maskSensitiveIds(clause);
            String lower = maskedClause.toLowerCase(Locale.ROOT);

            // Non-numeric special extractors first (tax_regime, employer, custom.*)
            Matcher regM = REGIME.matcher(maskedClause);
            if (regM.find() && fieldByKey.containsKey("tax_regime")) {
                String reg = regM.group(1).substring(0, 1).toUpperCase(Locale.ROOT) + regM.group(1).substring(1).toLowerCase(Locale.ROOT) + " regime";
                found.putIfAbsent("tax_regime", new Candidate("tax_regime", reg,
                        new FinanceModels.FactValue(null, null, "NONE", reg), 0.90, clipQuote(maskedClause)));
            }
            Matcher empM = EMPLOYER.matcher(maskedClause);
            if (empM.find() && fieldByKey.containsKey("employer")) {
                String emp = empM.group(1).trim();
                found.putIfAbsent("employer", new Candidate("employer", emp,
                        new FinanceModels.FactValue(null, null, "NONE", emp), 0.85, clipQuote(maskedClause)));
            }
            Matcher depM = DEPENDENTS.matcher(maskedClause);
            if (depM.find()) {
                String depVal = depM.group(1) + " " + depM.group(2).toLowerCase(Locale.ROOT);
                found.putIfAbsent("custom.dependents", new Candidate("custom.dependents", depVal,
                        new FinanceModels.FactValue(null, null, "NONE", depVal), 0.85, clipQuote(maskedClause)));
            }
            Matcher planM = PLANNED.matcher(maskedClause);
            if (planM.find()) {
                String pVal = planM.group(1).trim();
                found.putIfAbsent("custom.planned_purchase", new Candidate("custom.planned_purchase", pVal,
                        new FinanceModels.FactValue(null, null, "NONE", pVal), 0.82, clipQuote(maskedClause)));
            }

            FinanceModels.FinanceField matched = bestMatchingField(lower, catalogue);
            if (matched != null && !"tax_regime".equals(matched.key()) && !"employer".equals(matched.key())) {
                BigDecimal amt = FinanceParser.parseAmount(maskedClause);
                if (amt != null) {
                    FinanceModels.FactValue parsed = FinanceParser.parse(maskedClause, matched.defaultPeriod());
                    double conf = matchedExactly(lower, matched) ? 0.92 : 0.72;
                    if (HEDGE_CUE.matcher(maskedClause).find()) {
                        conf = Math.max(0.55, conf - 0.25);
                    }
                    found.putIfAbsent(matched.key(), new Candidate(matched.key(), maskedClause, parsed, conf, clipQuote(maskedClause)));
                }
            }
        }
        return List.copyOf(found.values());
    }

    private static FinanceModels.FinanceField bestMatchingField(String lowerClause, List<FinanceModels.FinanceField> catalogue) {
        FinanceModels.FinanceField best = null;
        int bestLen = 0;
        for (FinanceModels.FinanceField f : catalogue) {
            List<String> terms = new ArrayList<>();
            terms.add(f.label().toLowerCase(Locale.ROOT));
            terms.add(f.key().replace('_', ' '));
            terms.addAll(f.synonyms());
            for (String term : terms) {
                if (term == null || term.isBlank()) continue;
                String lt = term.toLowerCase(Locale.ROOT);
                if (lowerClause.contains(lt) && lt.length() > bestLen) {
                    best = f;
                    bestLen = lt.length();
                }
            }
        }
        return best;
    }

    private static boolean matchedExactly(String lower, FinanceModels.FinanceField f) {
        if (lower.contains(f.label().toLowerCase(Locale.ROOT)) || lower.contains(f.key().replace('_', ' '))) {
            return true;
        }
        for (String s : f.synonyms()) {
            if (s != null && !s.isBlank() && lower.contains(s.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    public static ReconcileOutcome reconcile(FinanceModels.FinanceFact active, FinanceModels.FactValue candidate) {
        if (active == null || !"ACTIVE".equals(active.status())) return ReconcileOutcome.ADD;
        FinanceModels.FactValue prev = active.value();
        if (prev == null && candidate == null) return ReconcileOutcome.SKIP;
        if (prev == null || candidate == null) return ReconcileOutcome.UPDATE;

        if (prev.amount() != null && candidate.amount() != null) {
            boolean sameAmount = prev.amount().compareTo(candidate.amount()) == 0;
            boolean samePeriod = Objects.equals(normalizePeriod(prev.period()), normalizePeriod(candidate.period()));
            return sameAmount && samePeriod ? ReconcileOutcome.SKIP : ReconcileOutcome.UPDATE;
        }
        if (prev.amount() == null && candidate.amount() == null) {
            String pt = prev.text() == null ? "" : prev.text().trim();
            String ct = candidate.text() == null ? "" : candidate.text().trim();
            return pt.equalsIgnoreCase(ct) ? ReconcileOutcome.SKIP : ReconcileOutcome.UPDATE;
        }
        return ReconcileOutcome.UPDATE;
    }

    private static String normalizePeriod(String p) {
        return p == null || p.isBlank() ? "NONE" : p.trim().toUpperCase(Locale.ROOT);
    }

    private static String clipQuote(String q) {
        String s = q.replaceAll("\\s+", " ").trim();
        return s.length() <= 200 ? s : s.substring(0, 197) + "...";
    }
}
