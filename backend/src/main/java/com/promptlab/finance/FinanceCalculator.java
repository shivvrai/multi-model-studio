package com.promptlab.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Pure BigDecimal calculator for Finance Ask: computes annualised income by source, total annual/monthly income,
 * total deductions, and a net-pay verification check against stored active facts.
 */
public final class FinanceCalculator {
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);

    private FinanceCalculator() {}

    public static List<FinanceModels.ComputedMetric> computeAll(List<FinanceModels.FinanceFact> activeFacts,
                                                                Map<String, FinanceModels.FinanceField> fieldMap) {
        if (activeFacts == null || activeFacts.isEmpty()) return List.of();
        Map<String, FinanceModels.FinanceFact> byKey = new LinkedHashMap<>();
        // Never include VAGUE / unconfirmed facts in exact BigDecimal totals
        for (FinanceModels.FinanceFact f : activeFacts) {
            if ("CLEAR".equalsIgnoreCase(f.clarity())) {
                byKey.put(f.fieldKey(), f);
            }
        }
        if (byKey.isEmpty()) return List.of();

        List<FinanceModels.ComputedMetric> metrics = new ArrayList<>();
        int idx = 1;

        // C1: Annual income breakdown & total annual income derived dynamically from catalogue group = INCOME
        BigDecimal totalAnnualIncome = BigDecimal.ZERO;
        List<Long> incomeFactIds = new ArrayList<>();
        List<String> incomeParts = new ArrayList<>();

        boolean hasGross = byKey.containsKey("gross_salary");
        boolean hasSalaryBreakdown = !hasGross && (byKey.containsKey("basic") || byKey.containsKey("hra") || byKey.containsKey("special_allowance"));
        Set<String> excludedIncome = new HashSet<>();
        if (hasGross) {
            excludedIncome.addAll(List.of("basic", "hra", "special_allowance", "net_pay"));
        } else if (hasSalaryBreakdown) {
            excludedIncome.add("net_pay");
        }

        for (FinanceModels.FinanceFact f : byKey.values()) {
            if (!"INCOME".equalsIgnoreCase(f.group())) continue;
            if (excludedIncome.contains(f.fieldKey())) continue;
            if (f.value() == null || f.value().amount() == null) continue;
            String defPeriod = Optional.ofNullable(fieldMap.get(f.fieldKey())).map(FinanceModels.FinanceField::defaultPeriod).orElse("MONTHLY");
            BigDecimal annual = FinanceParser.toAnnual(f.value(), defPeriod);
            if (annual == null) continue;
            totalAnnualIncome = totalAnnualIncome.add(annual);
            incomeFactIds.add(f.id());
            incomeParts.add(f.label() + " (" + FinanceParser.formatValue(f.value()) + " -> ₹" + FinanceParser.formatInrNumber(annual) + "/yr) [F" + f.id() + "]");
        }
        if (!incomeFactIds.isEmpty()) {
            BigDecimal monthlyAvg = totalAnnualIncome.divide(MONTHS, 2, RoundingMode.HALF_EVEN);
            metrics.add(new FinanceModels.ComputedMetric(
                    "C" + (idx++),
                    "Total annual income",
                    String.join(" + ", incomeParts),
                    totalAnnualIncome.setScale(2, RoundingMode.HALF_EVEN),
                    monthlyAvg,
                    List.copyOf(incomeFactIds),
                    null));
        }

        // C2: Total deductions & taxes derived dynamically from catalogue groups DEDUCTION & TAX (excluding personal rent_paid unless payroll)
        BigDecimal totalAnnualDed = BigDecimal.ZERO;
        List<Long> dedFactIds = new ArrayList<>();
        List<String> dedParts = new ArrayList<>();
        for (FinanceModels.FinanceFact f : byKey.values()) {
            if (!"DEDUCTION".equalsIgnoreCase(f.group()) && !"TAX".equalsIgnoreCase(f.group())) continue;
            if ("rent_paid".equals(f.fieldKey())) continue;
            if (f.value() == null || f.value().amount() == null) continue;
            String defPeriod = Optional.ofNullable(fieldMap.get(f.fieldKey())).map(FinanceModels.FinanceField::defaultPeriod).orElse("MONTHLY");
            BigDecimal annual = FinanceParser.toAnnual(f.value(), defPeriod);
            if (annual == null) continue;
            totalAnnualDed = totalAnnualDed.add(annual);
            dedFactIds.add(f.id());
            dedParts.add(f.label() + " (₹" + FinanceParser.formatInrNumber(annual) + "/yr) [F" + f.id() + "]");
        }
        if (!dedFactIds.isEmpty()) {
            metrics.add(new FinanceModels.ComputedMetric(
                    "C" + (idx++),
                    "Total annual deductions & tax",
                    String.join(" + ", dedParts),
                    totalAnnualDed.setScale(2, RoundingMode.HALF_EVEN),
                    totalAnnualDed.divide(MONTHS, 2, RoundingMode.HALF_EVEN),
                    List.copyOf(dedFactIds),
                    null));
        }

        // C3: Net pay check = gross_salary - monthly payroll deductions vs reported net_pay
        FinanceModels.FinanceFact gross = byKey.get("gross_salary");
        FinanceModels.FinanceFact net = byKey.get("net_pay");
        if (gross != null && gross.value().amount() != null) {
            BigDecimal grossM = FinanceParser.toMonthly(gross.value(), "MONTHLY");
            BigDecimal dedM = BigDecimal.ZERO;
            List<Long> netIds = new ArrayList<>(List.of(gross.id()));
            List<String> netTerms = new ArrayList<>(List.of("Gross ₹" + FinanceParser.formatInrNumber(grossM) + " [F" + gross.id() + "]"));
            for (String dk : List.of("pf", "professional_tax", "tds")) {
                FinanceModels.FinanceFact df = byKey.get(dk);
                if (df != null && df.value().amount() != null) {
                    BigDecimal dm = FinanceParser.toMonthly(df.value(), "MONTHLY");
                    dedM = dedM.add(dm);
                    netIds.add(df.id());
                    netTerms.add(df.label() + " ₹" + FinanceParser.formatInrNumber(dm) + " [F" + df.id() + "]");
                }
            }
            BigDecimal computedNetM = grossM.subtract(dedM).setScale(2, RoundingMode.HALF_EVEN);
            String note = null;
            if (net != null && net.value().amount() != null) {
                BigDecimal reportedNetM = FinanceParser.toMonthly(net.value(), "MONTHLY");
                BigDecimal diff = computedNetM.subtract(reportedNetM).abs();
                netIds.add(net.id());
                if (diff.compareTo(BigDecimal.TEN) > 0) {
                    note = "Mismatch: computed monthly net pay ₹" + FinanceParser.formatInrNumber(computedNetM)
                            + " differs from reported [F" + net.id() + "] ₹" + FinanceParser.formatInrNumber(reportedNetM)
                            + " by ₹" + FinanceParser.formatInrNumber(diff);
                } else {
                    note = "Matches reported net pay [F" + net.id() + "]";
                }
            }
            metrics.add(new FinanceModels.ComputedMetric(
                    "C" + idx,
                    "Monthly net pay check",
                    String.join(" - ", netTerms),
                    computedNetM.multiply(MONTHS).setScale(2, RoundingMode.HALF_EVEN),
                    computedNetM,
                    List.copyOf(netIds),
                    note));
        }

        return metrics;
    }
}
