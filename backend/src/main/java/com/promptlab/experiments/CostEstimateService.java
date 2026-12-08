package com.promptlab.experiments;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.budgets.BudgetService;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import com.promptlab.usage.CostCalculator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Estimates tokens and cost for a Playground run before it is sent, using the same validation as the run itself.
 * Input tokens: ~4 characters per token over the resolved system and user prompt (plus the schema in JSON mode).
 * Output tokens: this model's average answer length in the workspace over the last 30 days (3+ samples), otherwise
 * a default of 400, capped at the max output setting. The worst case uses the full max output budget.
 */
@Service
public class CostEstimateService {
    static final int DEFAULT_OUTPUT_TOKENS = 400;
    static final int MIN_HISTORY_SAMPLES = 3;

    public record ModelEstimate(long modelId, String displayName, String providerCode, int inputTokens,
                                int expectedOutputTokens, String outputBasis, int maxOutputTokens, boolean priced,
                                BigDecimal expectedCost, BigDecimal maxCost, String contextWindowError) {}

    public record Estimate(boolean demo, int inputTokens, List<ModelEstimate> models, BigDecimal expectedTotal,
                           BigDecimal maxTotal, boolean allPriced, List<BudgetService.Warning> budgetWarnings, String note) {}

    private final ExperimentService experiments;
    private final SettingsService settings;
    private final BudgetService budgets;
    private final JdbcClient jdbc;

    public CostEstimateService(ExperimentService experiments, SettingsService settings, BudgetService budgets, JdbcClient jdbc) {
        this.experiments = experiments;
        this.settings = settings;
        this.budgets = budgets;
        this.jdbc = jdbc;
    }

    public Estimate estimate(AuthUser u, ExperimentService.CreateRequest r) {
        ExperimentService.Plan plan = experiments.plan(u, r);
        boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
        int maxSetting = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);
        int input = TokenUsage.estimateTokens(plan.resolved().system()) + TokenUsage.estimateTokens(plan.resolved().user());
        // models without native structured output get the JSON Schema written into the prompt (plus a short instruction)
        int schemaTokens = "JSON".equals(plan.format()) && plan.schema() != null
                ? TokenUsage.estimateTokens(plan.schema().toString()) + 60 : 0;

        List<ModelEstimate> rows = new ArrayList<>();
        Map<Long, BigDecimal> costByModel = new LinkedHashMap<>();
        BigDecimal expectedTotal = BigDecimal.ZERO, maxTotal = BigDecimal.ZERO;
        boolean allPriced = true;
        for (ModelInfo m : plan.selected()) {
            int maxOut = Math.max(1, Math.min(m.maxOutputTokens(), maxSetting));
            int in = input + (m.supportsNativeJsonSchema() ? 0 : schemaTokens);
            Integer avg = averageOutput(u.workspaceId(), m.id(), demo);
            int expectedOut = Math.min(maxOut, avg != null ? avg : DEFAULT_OUTPUT_TOKENS);
            String basis = avg != null ? "HISTORY" : "DEFAULT";
            BigDecimal expected = null, max = null;
            if (m.activePricing() != null) {
                expected = CostCalculator.calculate(m.activePricing(), usage(in, expectedOut)).totalCost();
                max = CostCalculator.calculate(m.activePricing(), usage(in, maxOut)).totalCost();
                expectedTotal = expectedTotal.add(expected);
                maxTotal = maxTotal.add(max);
            } else {
                allPriced = false;
            }
            costByModel.put(m.id(), expected);
            rows.add(new ModelEstimate(m.id(), m.displayName(), m.providerCode(), in, expectedOut, basis, maxOut,
                    m.activePricing() != null, expected, max, TokenUsage.contextWindowError(m, in, maxOut)));
        }
        String note = demo
                ? "Demo mode: answers are simulated and nothing is charged. Costs show what the run would cost live."
                : "Estimate only: input is about 4 characters per token; output uses each model's recent average answer length.";
        return new Estimate(demo, input, rows, expectedTotal, maxTotal, allPriced, budgets.warningsFor(u, costByModel), note);
    }

    private static TokenUsage usage(int in, int out) { return new TokenUsage(in, out, 0, 0, UsageSource.ESTIMATED); }

    /** Average output tokens of this model's Playground runs in the last 30 days, or null with too few samples. */
    private Integer averageOutput(long ws, long modelId, boolean demo) {
        Map<String, Object> row = jdbc.sql("""
                SELECT count(*) AS n, avg(ur.output_tokens) AS a
                FROM usage_records ur JOIN users u ON u.id = ur.user_id
                WHERE u.workspace_id = :ws AND ur.model_id = :mid AND ur.execution_run_id IS NOT NULL
                  AND ur.created_at >= :from AND ur.output_tokens > 0
                  AND (CASE WHEN :demo THEN ur.usage_source = 'DEMO' ELSE ur.usage_source <> 'DEMO' END)""")
                .param("ws", ws).param("mid", modelId).param("from", OffsetDateTime.now().minusDays(30)).param("demo", demo)
                .query().singleRow();
        long n = ((Number) row.get("n")).longValue();
        if (n < MIN_HISTORY_SAMPLES || row.get("a") == null) return null;
        return (int) Math.round(((Number) row.get("a")).doubleValue());
    }
}
