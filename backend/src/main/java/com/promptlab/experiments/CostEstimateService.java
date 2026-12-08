package com.promptlab.experiments;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.budgets.BudgetService;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.ExactTokenCounter;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import com.promptlab.usage.CostCalculator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Estimates tokens and cost for a Playground/Ask run before it is sent, using the same validation as the run itself.
 * Input tokens use jtokkit (exact for true OpenAI models; estimated ±15% or optional LIVE count APIs for others),
 * including message framing and prompt-inlined schemas. Output tokens use each model's recent average for that
 * detail mode (3+ samples) or mode defaults (LOW 150, MEDIUM 400, HIGH 1000), with worst-case capped by the mode limit.
 */
@Service
public class CostEstimateService {
    static final int MIN_HISTORY_SAMPLES = 3;

    public record ModelEstimate(long modelId, String displayName, String providerCode, int inputTokens,
                                String basis, int expectedOutputTokens, String outputBasis, int maxOutputTokens, boolean priced,
                                BigDecimal expectedCost, BigDecimal maxCost, String contextWindowError) {}

    public record Estimate(boolean demo, int inputTokens, String basis, String responseDetail, List<ModelEstimate> models,
                           BigDecimal expectedTotal, BigDecimal maxTotal, boolean allPriced,
                           List<BudgetService.Warning> budgetWarnings, String note) {}

    private final ExperimentService experiments;
    private final ExperimentRepository repo;
    private final SettingsService settings;
    private final BudgetService budgets;
    private final ExactTokenCounter tokenCounter;
    private final JdbcClient jdbc;

    public CostEstimateService(ExperimentService experiments, ExperimentRepository repo, SettingsService settings,
                               BudgetService budgets, ExactTokenCounter tokenCounter, JdbcClient jdbc) {
        this.experiments = experiments;
        this.repo = repo;
        this.settings = settings;
        this.budgets = budgets;
        this.tokenCounter = tokenCounter;
        this.jdbc = jdbc;
    }

    public Estimate estimate(AuthUser u, ExperimentService.CreateRequest r) {
        ExperimentService.Plan plan = experiments.plan(u, r);
        ResponseDetail detail = plan.responseDetail();
        boolean demo = "DEMO".equals(settings.executionMode(u.workspaceId()));
        int maxSetting = settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096);
        String effectiveSystem = ResponseDetail.effectiveSystem(plan.resolved().system(), detail, plan.format());
        List<ChatMessage> msgs = List.of(ChatMessage.user(plan.resolved().user()));

        List<ModelEstimate> rows = new ArrayList<>();
        Map<Long, BigDecimal> costByModel = new LinkedHashMap<>();
        BigDecimal expectedTotal = BigDecimal.ZERO, maxTotal = BigDecimal.ZERO;
        boolean allPriced = true;
        boolean anyExact = false, anyEstimated = false;

        for (ModelInfo m : plan.selected()) {
            boolean thinking = ResponseDetail.isThinkingModel(m, repo.hasReasoningHistory(u.workspaceId(), m.id()));
            int maxOut = ResponseDetail.computeMaxOutputTokens(detail, plan.format(), m.maxOutputTokens(),
                    maxSetting, thinking, ResponseDetail.REASONING_ALLOWANCE_TOKENS);
            ExactTokenCounter.Result inRes = tokenCounter.countInputTokens(m, effectiveSystem, msgs,
                    plan.format(), plan.schema(), demo);
            int in = inRes.tokens();
            if (ExactTokenCounter.BASIS_EXACT.equals(inRes.basis())) anyExact = true;
            else anyEstimated = true;

            Integer avg = averageOutput(u.workspaceId(), m.id(), detail.name(), demo);
            int expectedOut = Math.min(maxOut, avg != null ? avg : detail.defaultOutputTokens());
            String outBasis = avg != null ? "HISTORY" : "DEFAULT";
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
            rows.add(new ModelEstimate(m.id(), m.displayName(), m.providerCode(), in, inRes.basis(), expectedOut,
                    outBasis, maxOut, m.activePricing() != null, expected, max,
                    TokenUsage.contextWindowError(m, in, maxOut)));
        }

        int summaryInput = rows.isEmpty() ? 0 : rows.get(0).inputTokens();
        String overallBasis = anyExact && anyEstimated ? "mixed"
                : (anyExact ? ExactTokenCounter.BASIS_EXACT : ExactTokenCounter.BASIS_ESTIMATE);
        String note = demo
                ? "Demo mode: answers are simulated and nothing is charged. Costs show what the run would cost live."
                : "Input uses OpenAI BPE tokenization (exact for OpenAI; ±15% estimate for Anthropic, Gemini, and custom gateways). Output uses recent averages or mode defaults, capped by the answer detail window.";
        return new Estimate(demo, summaryInput, overallBasis, detail.name(), rows, expectedTotal, maxTotal,
                allPriced, budgets.warningsFor(u, costByModel), note);
    }

    private static TokenUsage usage(int in, int out) { return new TokenUsage(in, out, 0, 0, UsageSource.ESTIMATED); }

    /** Average output tokens of this model's runs in this detail mode in the last 30 days, or null with too few samples. */
    private Integer averageOutput(long ws, long modelId, String responseDetail, boolean demo) {
        Map<String, Object> row = jdbc.sql("""
                SELECT count(*) AS n, avg(ur.output_tokens) AS a
                FROM usage_records ur
                JOIN users u ON u.id = ur.user_id
                JOIN execution_runs xr ON xr.id = ur.execution_run_id
                JOIN experiments xe ON xe.id = xr.experiment_id
                WHERE u.workspace_id = :ws AND ur.model_id = :mid AND ur.execution_run_id IS NOT NULL
                  AND xe.response_detail = :detail
                  AND ur.created_at >= :from AND ur.output_tokens > 0
                  AND (CASE WHEN :demo THEN ur.usage_source = 'DEMO' ELSE ur.usage_source <> 'DEMO' END)""")
                .param("ws", ws).param("mid", modelId).param("detail", responseDetail)
                .param("from", OffsetDateTime.now().minusDays(30)).param("demo", demo)
                .query().singleRow();
        long n = ((Number) row.get("n")).longValue();
        if (n < MIN_HISTORY_SAMPLES || row.get("a") == null) return null;
        return (int) Math.round(((Number) row.get("a")).doubleValue());
    }
}
