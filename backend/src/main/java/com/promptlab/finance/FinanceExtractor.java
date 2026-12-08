package com.promptlab.finance;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic rule-based + synonym extractor for DEMO mode, plus quality classification (subject/tense/clarity),
 * trust-order tolerance (±5%), 10x sanity bounds, and reconciliation helpers shared with LIVE extraction.
 */
public final class FinanceExtractor {
    public enum Subject { SELF, OTHER, HYPOTHETICAL, UNCLEAR }
    public enum Tense { CURRENT, PAST }
    public enum Clarity { CLEAR, VAGUE }
    public enum ReconcileOutcome { SKIP, ADD, UPDATE }

    private static final Pattern CORRECTION_CUE = Pattern.compile(
            "(?i)\\b(actually|now|changed|not anymore|instead|updated|revised|increased(?:\\s+to)?|reduced(?:\\s+to)?|raised(?:\\s+to)?|hiked(?:\\s+to)?|new\\s+salary|from\\s+this\\s+month|cut\\s+to)\\b");
    private static final Pattern HEDGE_CUE = Pattern.compile(
            "(?i)\\b(around|approx|approximately|roughly|maybe|perhaps|probably|i\\s+think|about|or\\s+so)\\b|~");
    private static final Pattern RANGE_CUE = Pattern.compile(
            "(?i)\\b\\d[\\d,]*(?:\\.\\d+)?\\s*(?:k|l|lac|lakh|lakhs|cr|crore)?\\s*(?:-|–|to)\\s*\\d");
    private static final Pattern OTHER_SUBJECT = Pattern.compile(
            "(?i)\\b(my\\s+(?:friend|brother|sister|colleague|coworker|boss|neighbor|neighbour|cousin|uncle|aunt|wife|husband|partner)|someone|some\\s+guy|somebody|a\\s+friend|he\\s+(?:earns?|makes?|gets?|has|receives?)|she\\s+(?:earns?|makes?|gets?|has|receives?)|they\\s+(?:earn|make|get|have|receive))\\b");
    private static final Pattern HYPOTHETICAL_CUE = Pattern.compile(
            "(?i)\\b(if\\s+(?:someone|i|you|a\\s+person|we)|suppose|hypothetically|imagine|i\\s+wish|wish\\s+i|dream\\s+of|lol|haha|jk|joking)\\b");
    private static final Pattern PAST_CUE = Pattern.compile(
            "(?i)\\b(last\\s+year|previous\\s+year|previously|earlier\\s+year|years?\\s+ago|used\\s+to|in\\s+20[012]\\d)\\b|\\bwas\\s+(?:around\\s+|about\\s+)?(?:₹|rs\\.?|inr)?\\s*\\d");
    private static final Pattern HAS_NUMBER = Pattern.compile("\\d");
    private static final Pattern REGIME = Pattern.compile("(?i)\\b(old|new)\\s*(?:tax\\s*)?regime\\b");
    private static final Pattern EMPLOYER = Pattern.compile("(?i)(?:work\\s+(?:at|for)|employer\\s*(?:is|:)|joined)\\s+([A-Z][A-Za-z0-9 &.,'-]{2,50})");
    private static final Pattern DEPENDENTS = Pattern.compile("(?i)\\b(\\d+)\\s+(kids?|children|dependents?)\\b");
    private static final Pattern PLANNED = Pattern.compile("(?i)\\bplanning\\s+to\\s+(?:buy|save\\s+for|get)\\s+(?:a\\s+)?([A-Za-z0-9 ]{3,45})");

    public record Candidate(String fieldKey, String rawValue, FinanceModels.FactValue value,
                            double confidence, String quote,
                            Subject subject, Tense tense, Clarity clarity, boolean hasChangeWord) {
        public Candidate(String fieldKey, String rawValue, FinanceModels.FactValue value,
                         double confidence, String quote) {
            this(fieldKey, rawValue, value, confidence, quote, Subject.SELF, Tense.CURRENT, Clarity.CLEAR, false);
        }
    }

    private FinanceExtractor() {}

    public static boolean shouldRunExtractor(String message, List<FinanceModels.FinanceField> catalogue) {
        if (message == null || message.isBlank()) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        if (FinanceSafetyFilter.containsSecret(message)) return true;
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

            Subject subject = detectSubject(maskedClause);
            if (subject == Subject.OTHER || subject == Subject.HYPOTHETICAL) {
                continue; // Never extract third-party, jokes, wishes, or hypotheticals
            }
            boolean isQuestion = lower.endsWith("?") || lower.startsWith("what ") || lower.startsWith("how ");
            Tense tense = !isQuestion && PAST_CUE.matcher(maskedClause).find() ? Tense.PAST : Tense.CURRENT;
            boolean hasChangeWord = CORRECTION_CUE.matcher(maskedClause).find();
            boolean hasHedge = HEDGE_CUE.matcher(maskedClause).find() || RANGE_CUE.matcher(maskedClause).find();
            Clarity baseClarity = (subject == Subject.UNCLEAR || hasHedge) ? Clarity.VAGUE : Clarity.CLEAR;

            // Non-numeric / custom extractors first
            Matcher regM = REGIME.matcher(maskedClause);
            if (regM.find() && fieldByKey.containsKey("tax_regime")) {
                String reg = regM.group(1).substring(0, 1).toUpperCase(Locale.ROOT) + regM.group(1).substring(1).toLowerCase(Locale.ROOT) + " regime";
                found.putIfAbsent("tax_regime", new Candidate("tax_regime", reg,
                        new FinanceModels.FactValue(null, null, "NONE", reg),
                        baseClarity == Clarity.VAGUE ? 0.70 : 0.90, clipQuote(maskedClause),
                        subject, tense, baseClarity, hasChangeWord));
            }
            Matcher empM = EMPLOYER.matcher(maskedClause);
            if (empM.find() && fieldByKey.containsKey("employer")) {
                String emp = empM.group(1).trim();
                found.putIfAbsent("employer", new Candidate("employer", emp,
                        new FinanceModels.FactValue(null, null, "NONE", emp),
                        baseClarity == Clarity.VAGUE ? 0.70 : 0.85, clipQuote(maskedClause),
                        subject, tense, baseClarity, hasChangeWord));
            }
            Matcher depM = DEPENDENTS.matcher(maskedClause);
            if (depM.find()) {
                String depVal = depM.group(1) + " " + depM.group(2).toLowerCase(Locale.ROOT);
                found.putIfAbsent("custom.dependents", new Candidate("custom.dependents", depVal,
                        new FinanceModels.FactValue(null, null, "NONE", depVal),
                        baseClarity == Clarity.VAGUE ? 0.70 : 0.85, clipQuote(maskedClause),
                        subject, tense, baseClarity, hasChangeWord));
            }
            Matcher planM = PLANNED.matcher(maskedClause);
            if (planM.find()) {
                String pVal = planM.group(1).trim();
                found.putIfAbsent("custom.planned_purchase", new Candidate("custom.planned_purchase", pVal,
                        new FinanceModels.FactValue(null, null, "NONE", pVal),
                        baseClarity == Clarity.VAGUE ? 0.70 : 0.82, clipQuote(maskedClause),
                        subject, tense, baseClarity, hasChangeWord));
            }

            FinanceModels.FinanceField matched = bestMatchingField(lower, catalogue);
            if (matched != null && !"tax_regime".equals(matched.key()) && !"employer".equals(matched.key())) {
                BigDecimal amt = FinanceParser.parseAmount(maskedClause);
                if (amt != null) {
                    FinanceModels.FactValue parsed = FinanceParser.parse(maskedClause, matched.defaultPeriod());
                    boolean missingPeriod = "NONE".equals(parsed.period());
                    Clarity itemClarity = (baseClarity == Clarity.VAGUE || missingPeriod) ? Clarity.VAGUE : Clarity.CLEAR;
                    double conf = matchedExactly(lower, matched) ? 0.92 : 0.72;
                    if (itemClarity == Clarity.VAGUE) {
                        conf = Math.min(conf, 0.72);
                    }
                    found.putIfAbsent(matched.key(), new Candidate(matched.key(), maskedClause, parsed, conf,
                            clipQuote(maskedClause), subject, tense, itemClarity, hasChangeWord));
                }
            }
        }
        return List.copyOf(found.values());
    }

    public static Subject detectSubject(String text) {
        if (text == null || text.isBlank()) return Subject.UNCLEAR;
        if (HYPOTHETICAL_CUE.matcher(text).find()) return Subject.HYPOTHETICAL;
        if (OTHER_SUBJECT.matcher(text).find()) return Subject.OTHER;
        return Subject.SELF;
    }

    /** Returns true when candidate and existing CLEAR fact differ by at most ±5% on annualized (or raw) amount. */
    public static boolean withinTolerancePercent(FinanceModels.FactValue candidate,
                                                 FinanceModels.FactValue existing,
                                                 String defaultPeriod,
                                                 double maxFraction) {
        if (candidate == null || existing == null || candidate.amount() == null || existing.amount() == null) {
            return false;
        }
        BigDecimal cAnn = FinanceParser.toAnnual(candidate, defaultPeriod);
        BigDecimal eAnn = FinanceParser.toAnnual(existing, defaultPeriod);
        if (cAnn == null || eAnn == null || eAnn.signum() == 0) return false;
        BigDecimal ratio = cAnn.subtract(eAnn).abs().divide(eAnn.abs(), 6, RoundingMode.HALF_UP);
        return ratio.compareTo(BigDecimal.valueOf(maxFraction)) <= 0;
    }

    /** Flags implausibly large values (>10x active payslip salary) so they are never auto-saved as CLEAR. */
    public static boolean failsTenXSanityCheck(FinanceModels.FactValue candidate,
                                               List<FinanceModels.FinanceFact> activeFacts,
                                               String fieldKey,
                                               Map<String, FinanceModels.FinanceField> fieldMap) {
        if (candidate == null || candidate.amount() == null || activeFacts == null) return false;
        // Look for an anchor salary fact from FORM or MANUAL first, else any CLEAR salary fact
        BigDecimal anchorAnnual = null;
        for (String anchorKey : List.of("gross_salary", "net_pay", "basic")) {
            Optional<FinanceModels.FinanceFact> fOpt = activeFacts.stream()
                    .filter(f -> anchorKey.equals(f.fieldKey()) && "CLEAR".equalsIgnoreCase(f.clarity())
                            && f.value() != null && f.value().amount() != null)
                    .findFirst();
            if (fOpt.isPresent()) {
                anchorAnnual = FinanceParser.toAnnual(fOpt.get().value(), "MONTHLY");
                break;
            }
        }
        if (anchorAnnual == null || anchorAnnual.signum() <= 0) return false;
        String defPeriod = Optional.ofNullable(fieldMap.get(fieldKey)).map(FinanceModels.FinanceField::defaultPeriod).orElse("MONTHLY");
        BigDecimal candAnnual = FinanceParser.toAnnual(candidate, defPeriod);
        if (candAnnual == null) return false;
        return candAnnual.compareTo(anchorAnnual.multiply(BigDecimal.TEN, MathContext.DECIMAL128)) > 0;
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
        // Fallback: bare "salary" maps to gross_salary when more specific fields (net/basic/hra) didn't match
        if (best == null && lowerClause.contains("salary")) {
            return catalogue.stream().filter(f -> "gross_salary".equals(f.key())).findFirst().orElse(null);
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
        return lower.contains("salary") && "gross_salary".equals(f.key());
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
