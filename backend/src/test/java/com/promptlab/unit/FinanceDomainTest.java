package com.promptlab.unit;

import com.promptlab.finance.*;
import com.promptlab.finance.FinanceModels.*;
import com.promptlab.models.ModelInfo;
import com.promptlab.prompts.TemplateEngine;
import com.promptlab.providers.ChatMessage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FinanceDomainTest {

    private static final List<FinanceField> CATALOGUE = List.of(
            new FinanceField("gross_salary", "Gross salary", "INCOME", "MONTHLY", List.of("gross pay", "gross", "total salary")),
            new FinanceField("basic", "Basic salary", "INCOME", "MONTHLY", List.of("basic pay", "basic")),
            new FinanceField("hra", "HRA", "INCOME", "MONTHLY", List.of("house rent allowance")),
            new FinanceField("bonus", "Bonus", "INCOME", "ANNUAL", List.of("annual bonus", "variable pay")),
            new FinanceField("freelance_income", "Freelance income", "INCOME", "MONTHLY", List.of("freelancing", "freelance", "side income")),
            new FinanceField("net_pay", "Net pay", "INCOME", "MONTHLY", List.of("take-home", "in-hand")),
            new FinanceField("pf", "Provident Fund (PF)", "DEDUCTION", "MONTHLY", List.of("epf", "provident fund")),
            new FinanceField("tds", "TDS / Tax deducted", "TAX", "MONTHLY", List.of("tax deducted", "tds")),
            new FinanceField("rent_paid", "Rent paid", "DEDUCTION", "MONTHLY", List.of("kiraya", "monthly rent", "house rent")),
            new FinanceField("home_loan_emi", "Home loan EMI", "LOAN", "MONTHLY", List.of("emi", "home loan")),
            new FinanceField("employer", "Employer", "OTHER", "NONE", List.of("company")),
            new FinanceField("tax_regime", "Tax regime", "TAX", "NONE", List.of("new regime", "old regime"))
    );

    private static final Map<String, FinanceField> FIELD_MAP = CATALOGUE.stream()
            .collect(java.util.stream.Collectors.toMap(FinanceField::key, f -> f));

    @Test
    void parserHandlesTwentyPlusIndianNumericAndPeriodFormats() {
        record Case(String input, String fallbackPeriod, String expectedAmount, String expectedPeriod) {}
        List<Case> cases = List.of(
                new Case("20k", "MONTHLY", "20000", "MONTHLY"),
                new Case("₹20000", "MONTHLY", "20000", "MONTHLY"),
                new Case("Rs 1,20,000", "MONTHLY", "120000", "MONTHLY"),
                new Case("Rs. 1,50,000 per month", "ANNUAL", "150000", "MONTHLY"),
                new Case("INR 45,500", "MONTHLY", "45500", "MONTHLY"),
                new Case("2.5 lakh", "ANNUAL", "250000", "ANNUAL"),
                new Case("2.5L", "ANNUAL", "250000", "ANNUAL"),
                new Case("3.2 lac", "ANNUAL", "320000", "ANNUAL"),
                new Case("1 cr", "ANNUAL", "10000000", "ANNUAL"),
                new Case("1.25 crore", "ANNUAL", "12500000", "ANNUAL"),
                new Case("18 LPA", "MONTHLY", "1800000", "ANNUAL"),
                new Case("50k pm", "ANNUAL", "50000", "MONTHLY"),
                new Case("6L p.a.", "MONTHLY", "600000", "ANNUAL"),
                new Case("18,000/month", "NONE", "18000", "MONTHLY"),
                new Case("2,00,000/yr", "MONTHLY", "200000", "ANNUAL"),
                new Case("30k monthly", "ANNUAL", "30000", "MONTHLY"),
                new Case("1.5L yearly", "MONTHLY", "150000", "ANNUAL"),
                new Case("75 hazaar a month", "ANNUAL", "75000", "MONTHLY"),
                new Case("12,34,567", "MONTHLY", "1234567", "MONTHLY"),
                new Case("₹9,500.50", "MONTHLY", "9500.5", "MONTHLY"),
                new Case("25,000 a month", "NONE", "25000", "MONTHLY"),
                new Case("100k pa", "MONTHLY", "100000", "ANNUAL")
        );
        for (Case c : cases) {
            FactValue fv = FinanceParser.parse(c.input(), c.fallbackPeriod());
            assertThat(fv.amount()).as(c.input()).isEqualByComparingTo(new BigDecimal(c.expectedAmount()));
            assertThat(fv.period()).as(c.input()).isEqualTo(c.expectedPeriod());
        }
        assertThat(FinanceParser.parseAmount("2026-12-08")).isNull();
        assertThat(FinanceParser.formatInrNumber(new BigDecimal("120000"))).isEqualTo("1,20,000");
        assertThat(FinanceParser.formatInrNumber(new BigDecimal("1440000"))).isEqualTo("14,40,000");
        assertThat(FinanceParser.toAnnual(new FactValue(new BigDecimal("20000"), "INR", "MONTHLY", "20k"), "MONTHLY"))
                .isEqualByComparingTo("240000.00");
        assertThat(FinanceParser.toMonthly(new FactValue(new BigDecimal("1200000"), "INR", "ANNUAL", "12L"), "ANNUAL"))
                .isEqualByComparingTo("100000.00");
    }

    @Test
    void extractorSkipsNoiseThirdPartyHypotheticalsAndCapturesQualityCues() {
        assertThat(FinanceExtractor.shouldRunExtractor("hello there, thanks!", CATALOGUE)).isFalse();
        assertThat(FinanceExtractor.shouldRunExtractor("I also earn 20k a month freelancing", CATALOGUE)).isTrue();

        var c1 = FinanceExtractor.extractDeterministic("I also earn 20k a month freelancing", CATALOGUE);
        assertThat(c1).singleElement().satisfies(c -> {
            assertThat(c.fieldKey()).isEqualTo("freelance_income");
            assertThat(c.value().amount()).isEqualByComparingTo("20000");
            assertThat(c.value().period()).isEqualTo("MONTHLY");
            assertThat(c.confidence()).isGreaterThanOrEqualTo(0.8);
            assertThat(c.clarity()).isEqualTo(FinanceExtractor.Clarity.CLEAR);
        });

        var hedged = FinanceExtractor.extractDeterministic("bonus maybe 50k", CATALOGUE);
        assertThat(hedged).singleElement().satisfies(c -> {
            assertThat(c.fieldKey()).isEqualTo("bonus");
            assertThat(c.confidence()).isLessThan(0.8);
            assertThat(c.clarity()).isEqualTo(FinanceExtractor.Clarity.VAGUE);
        });

        var custom = FinanceExtractor.extractDeterministic("I have 2 kids and planning to buy a car; on new regime", CATALOGUE);
        assertThat(custom).extracting(FinanceExtractor.Candidate::fieldKey)
                .contains("custom.dependents", "custom.planned_purchase", "tax_regime");

        // 6b quality rules
        assertThat(FinanceExtractor.extractDeterministic("my friend earns 50 lakh", CATALOGUE)).isEmpty();
        assertThat(FinanceExtractor.extractDeterministic("I wish I earned 1 crore", CATALOGUE)).isEmpty();
        assertThat(FinanceExtractor.extractDeterministic("my salary was 60k last year", CATALOGUE))
                .singleElement().satisfies(c -> assertThat(c.tense()).isEqualTo(FinanceExtractor.Tense.PAST));
        assertThat(FinanceExtractor.extractDeterministic("my salary increased to 90k", CATALOGUE))
                .singleElement().satisfies(c -> {
                    assertThat(c.fieldKey()).isEqualTo("gross_salary");
                    assertThat(c.hasChangeWord()).isTrue();
                    assertThat(c.clarity()).isEqualTo(FinanceExtractor.Clarity.CLEAR);
                });
        assertThat(FinanceExtractor.withinTolerancePercent(
                new FactValue(new BigDecimal("70000"), "INR", "MONTHLY", "70k"),
                new FactValue(new BigDecimal("68000"), "INR", "MONTHLY", "68,000"),
                "MONTHLY", 0.05)).isTrue();
    }

    @Test
    void reconcileDetectsSkipAddAndUpdateAcrossFormattedEquivalents() {
        FactValue stored = new FactValue(new BigDecimal("120000.00"), "INR", "MONTHLY", "₹1,20,000");
        FinanceFact active = new FinanceFact(1L, 10L, "net_pay", "Net pay", "INCOME",
                stored, "FORM", null, null, 1.0, "ACTIVE", null, OffsetDateTime.now(), List.of());

        assertThat(FinanceExtractor.reconcile(null, stored)).isEqualTo(FinanceExtractor.ReconcileOutcome.ADD);
        assertThat(FinanceExtractor.reconcile(active, new FactValue(new BigDecimal("120000"), "INR", "MONTHLY", "1.2L")))
                .isEqualTo(FinanceExtractor.ReconcileOutcome.SKIP);
        assertThat(FinanceExtractor.reconcile(active, new FactValue(new BigDecimal("130000"), "INR", "MONTHLY", "1.3L")))
                .isEqualTo(FinanceExtractor.ReconcileOutcome.UPDATE);
        assertThat(FinanceExtractor.reconcile(active, new FactValue(new BigDecimal("120000"), "INR", "ANNUAL", "1.2L pa")))
                .isEqualTo(FinanceExtractor.ReconcileOutcome.UPDATE);
    }

    @Test
    void safetyFilterRejectsCredentialsAndMasksNationalIds() {
        assertThat(FinanceSafetyFilter.containsSecret("My netbanking password is secret123")).isTrue();
        assertThat(FinanceSafetyFilter.containsSecret("The OTP was 482910")).isTrue();
        assertThat(FinanceSafetyFilter.containsSecret("My CVV is 451")).isTrue();
        assertThat(FinanceSafetyFilter.containsSecret("Card number 4532 0151 1283 0366")).isTrue();
        assertThat(FinanceSafetyFilter.containsSecret("My gross salary is ₹1,50,000 per month")).isFalse();

        assertThat(FinanceSafetyFilter.maskSensitiveIds("PAN ABCDE1234F")).isEqualTo("PAN XXXXXX234F");
        assertThat(FinanceSafetyFilter.maskSensitiveIds("Aadhaar 1234 5678 9012")).isEqualTo("Aadhaar XXXXXXXX9012");
    }

    @Test
    void calculatorUsesBigDecimalMatchesNetPayAndExcludesVagueFacts() {
        OffsetDateTime now = OffsetDateTime.now();
        List<FinanceFact> facts = List.of(
                new FinanceFact(1L, 5L, "gross_salary", "Gross salary", "INCOME",
                        new FactValue(new BigDecimal("150000"), "INR", "MONTHLY", "1,50,000"), "FORM", null, null, 1.0, "ACTIVE", null, now, List.of()),
                new FinanceFact(2L, 5L, "freelance_income", "Freelance income", "INCOME",
                        new FactValue(new BigDecimal("20000"), "INR", "MONTHLY", "20k"), "CHAT", 9L, null, 0.92, "ACTIVE", null, now, List.of()),
                new FinanceFact(3L, 5L, "pf", "Provident Fund (PF)", "DEDUCTION",
                        new FactValue(new BigDecimal("12000"), "INR", "MONTHLY", "12,000"), "FORM", null, null, 1.0, "ACTIVE", null, now, List.of()),
                new FinanceFact(4L, 5L, "tds", "TDS", "TAX",
                        new FactValue(new BigDecimal("18000"), "INR", "MONTHLY", "18,000"), "FORM", null, null, 1.0, "ACTIVE", null, now, List.of()),
                new FinanceFact(5L, 5L, "net_pay", "Net pay", "INCOME",
                        new FactValue(new BigDecimal("120000"), "INR", "MONTHLY", "1,20,000"), "FORM", null, null, 1.0, "ACTIVE", null, now, List.of())
        );
        List<ComputedMetric> metrics = FinanceCalculator.computeAll(facts, FIELD_MAP);
        assertThat(metrics).extracting(ComputedMetric::id).containsExactly("C1", "C2", "C3");
        assertThat(metrics.get(0).annualAmount()).isEqualByComparingTo("2040000.00");
        assertThat(metrics.get(0).monthlyAmount()).isEqualByComparingTo("170000.00");
        assertThat(metrics.get(1).annualAmount()).isEqualByComparingTo("360000.00");
        assertThat(metrics.get(2).monthlyAmount()).isEqualByComparingTo("120000.00");
        assertThat(metrics.get(2).note()).contains("Matches reported net pay");

        // Exclude VAGUE facts from exact BigDecimal totals
        FinanceFact vagueBonus = new FinanceFact(6L, 5L, "bonus", "Bonus", "INCOME",
                new FactValue(new BigDecimal("50000"), "INR", "ANNUAL", "50k"), "CHAT", 10L, null, 0.72, "VAGUE", "ACTIVE", null, now, List.of());
        List<FinanceFact> mixed = new ArrayList<>(facts);
        mixed.add(vagueBonus);
        assertThat(FinanceCalculator.computeAll(mixed, FIELD_MAP).get(0).annualAmount())
                .isEqualByComparingTo("2040000.00");
    }

    @Test
    void contextAssemblerPreservesFactsAndDropsOldestHistoryUnderTightBudget() {
        ModelInfo tinyModel = new ModelInfo(1L, "openai", "gpt-4o-mini", "GPT-4o mini",
                true, true, false, 450, 150, true, true, "MANUAL", null, null, null);
        FinanceFact fact = new FinanceFact(1L, 1L, "net_pay", "Net pay", "INCOME",
                new FactValue(new BigDecimal("120000"), "INR", "MONTHLY", "1,20,000"),
                "FORM", null, null, 1.0, "ACTIVE", null, OffsetDateTime.now(), List.of());
        ComputedMetric metric = new ComputedMetric("C1", "Total annual income", "12 * 1,20,000",
                new BigDecimal("1440000"), new BigDecimal("120000"), List.of(1L), null);

        StringBuilder longMsg = new StringBuilder();
        for (int i = 0; i < 180; i++) longMsg.append("alpha").append(i).append(" budget ");
        List<ChatMessage> history = List.of(
                ChatMessage.user("Oldest turn " + longMsg),
                ChatMessage.assistant("Oldest reply " + longMsg),
                ChatMessage.user("Recent turn")
        );
        FinanceContextAssembler.Assembled assembled = FinanceContextAssembler.assemble(
                "Help the user", List.of(fact), List.of(metric), history, "What is my net pay?", tinyModel, 150);

        assertThat(assembled.systemPrompt()).contains("[F1] Net pay").contains("[C1] Total annual income");
        assertThat(assembled.droppedHistoryCount()).isGreaterThan(0);
        assertThat(assembled.messages().get(assembled.messages().size() - 1).content()).isEqualTo("What is my net pay?");
    }

    @Test
    void numberVerifierAcceptsEquivalentsAndFlagsInventedFigures() {
        FinanceFact net = new FinanceFact(1L, 1L, "net_pay", "Net pay", "INCOME",
                new FactValue(new BigDecimal("120000"), "INR", "MONTHLY", "1,20,000"),
                "FORM", null, null, 1.0, "ACTIVE", null, OffsetDateTime.now(), List.of());
        ComputedMetric total = new ComputedMetric("C1", "Total annual income", "1,20,000 * 12",
                new BigDecimal("1440000"), new BigDecimal("120000"), List.of(1L), null);

        var ok = FinanceNumberVerifier.verify(
                "Your net pay is ₹1,20,000/month [F1] (from form, 8 Dec), which equals ₹14,40,000 per year [C1] (or 14.4 lakh). Section 80C is separate.",
                List.of(net), List.of(total), List.of("What is my yearly income?"));
        assertThat(ok.allVerified()).isTrue();
        assertThat(ok.unverifiedNumbers()).isEmpty();

        var invented = FinanceNumberVerifier.verify(
                "Your net pay is ₹1,20,000 [F1] and your bonus is ₹95,000.",
                List.of(net), List.of(total), List.of("What is my bonus?"));
        assertThat(invented.allVerified()).isFalse();
        assertThat(invented.unverifiedNumbers()).anyMatch(s -> s.contains("95,000"));
    }

    @Test
    void templateEngineRendersProfileVariablesSinglePassAndFlagsMissing() {
        TemplateEngine.Resolution ok = TemplateEngine.render(
                "User net pay: {{profile.net_pay}} at {{company}}",
                Map.of("company", "Acme {{profile.secret}}"),
                Set.of(),
                Map.of("net_pay", "₹1,20,000/month"));
        assertThat(ok.missing()).isEmpty();
        assertThat(ok.text()).isEqualTo("User net pay: ₹1,20,000/month at Acme {{profile.secret}}");
        assertThat(TemplateEngine.profileKeysIn("Hi {{profile.net_pay}} {{x}}")).containsExactly("net_pay");
        assertThat(TemplateEngine.variablesIn("Hi {{profile.net_pay}} {{x}}")).containsExactly("x");

        TemplateEngine.Resolution missing = TemplateEngine.render(
                "Bonus: {{profile.bonus}}", Map.of(), Set.of(), Map.of());
        assertThat(missing.missing()).containsExactly("profile.bonus");
    }
}
