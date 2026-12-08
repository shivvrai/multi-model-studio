package com.promptlab.usage;

import com.promptlab.models.ModelRegistryService;
import com.promptlab.models.Pricing;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;

/** Persists one usage row and its immutable cost snapshot per model call. Costs are always computed server-side. */
@Service
public class UsageService {
    private final JdbcClient jdbc;
    private final ModelRegistryService models;

    public UsageService(JdbcClient jdbc, ModelRegistryService models) {
        this.jdbc = jdbc;
        this.models = models;
    }

    public record Recorded(long usageId, TokenUsage usage, Pricing pricing, CostCalculator.Cost cost, String costBasis) {}

    @Transactional
    public Recorded record(long userId, long modelId, Long promptId, Long runId, Long messageId, TokenUsage u) {
        return insert(userId, modelId, promptId, runId, messageId, null, null, null, null, null, u);
    }

    /** Usage of an LLM-as-judge call made while grading an eval run (it is billed like any other model call). */
    @Transactional
    public Recorded recordJudge(long userId, long judgeModelId, long evalRunId, TokenUsage u) {
        return insert(userId, judgeModelId, null, null, null, evalRunId, null, null, null, null, u);
    }

    /** Usage of one model's answer in a compare chat. */
    @Transactional
    public Recorded recordArenaReply(long userId, long modelId, long replyId, TokenUsage u) {
        return insert(userId, modelId, null, null, null, null, replyId, null, null, null, u);
    }

    /** Usage of the LLM-as-judge call that compared the answers of one compare-chat turn. */
    @Transactional
    public Recorded recordArenaJudge(long userId, long judgeModelId, long turnId, TokenUsage u) {
        return insert(userId, judgeModelId, null, null, null, null, null, turnId, null, null, u);
    }

    /** Usage of a Finance Ask assistant chat answer. */
    @Transactional
    public Recorded recordAskMessage(long userId, long modelId, Long promptId, long askMessageId, TokenUsage u) {
        return insert(userId, modelId, promptId, null, null, null, null, null, askMessageId, null, u);
    }

    /** Usage of a model call with no run, message or compare origin: PROMPT_IMPROVEMENT, HEALTH_CHECK, or MEMORY_EXTRACTION. */
    @Transactional
    public Recorded recordOther(long userId, long modelId, String origin, TokenUsage u) {
        return insert(userId, modelId, null, null, null, null, null, null, null, origin, u);
    }

    private Recorded insert(long userId, long modelId, Long promptId, Long runId, Long messageId, Long judgeEvalRunId,
                            Long arenaReplyId, Long judgeArenaTurnId, Long askMessageId, String otherOrigin, TokenUsage u) {
        long usageId = jdbc.sql("""
                INSERT INTO usage_records (user_id, model_id, prompt_id, execution_run_id, message_id, judge_eval_run_id, arena_reply_id,
                                           judge_arena_turn_id, ask_message_id, other_origin, input_tokens, output_tokens, total_tokens,
                                           cached_input_tokens, reasoning_tokens, usage_source)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""")
                .param(userId).param(modelId).param(promptId).param(runId).param(messageId).param(judgeEvalRunId)
                .param(arenaReplyId).param(judgeArenaTurnId).param(askMessageId).param(otherOrigin)
                .param(u.inputTokens()).param(u.outputTokens()).param(u.totalTokens())
                .param(u.cachedInputTokens()).param(u.reasoningTokens()).param(u.source().name())
                .query(Long.class).single();
        Pricing p = models.activePricing(modelId).orElse(null);
        if (p == null) return new Recorded(usageId, u, null, null, null);
        CostCalculator.Cost c = CostCalculator.calculate(p, u);
        String basis = switch (u.source()) {
            case PROVIDER -> "PROVIDER_USAGE";
            case ESTIMATED -> "ESTIMATED_USAGE";
            case DEMO -> "DEMO";
        };
        jdbc.sql("""
                INSERT INTO cost_records (usage_record_id, pricing_id, pricing_version, input_rate_per_token, output_rate_per_token,
                                          cached_rate_per_token, long_context_applied, input_cost, output_cost, total_cost, currency, cost_basis)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""")
                .param(usageId).param(p.id()).param(p.version()).param(c.inputRatePerToken()).param(c.outputRatePerToken())
                .param(c.cachedRatePerToken()).param(c.longContextApplied()).param(c.inputCost()).param(c.outputCost())
                .param(c.totalCost()).param(p.currency()).param(basis).update();
        return new Recorded(usageId, u, p, c, basis);
    }

    /** Usage + cost snapshot for a run or message, shaped for API responses. */
    public Map<String, Object> forRun(long runId) { return find("execution_run_id", runId); }

    /** Usage + cost snapshots for several runs in one query, keyed by run id (runs without usage are absent). */
    public Map<Long, Map<String, Object>> forRuns(java.util.Collection<Long> runIds) {
        if (runIds.isEmpty()) return Map.of();
        Map<Long, Map<String, Object>> out = new java.util.HashMap<>();
        jdbc.sql("""
                SELECT ur.execution_run_id, ur.input_tokens, ur.output_tokens, ur.total_tokens, ur.cached_input_tokens, ur.reasoning_tokens,
                       ur.usage_source, cr.total_cost, cr.input_cost, cr.output_cost, cr.currency, cr.cost_basis, cr.pricing_version,
                       cr.pricing_id, cr.input_rate_per_token, cr.output_rate_per_token, cr.long_context_applied
                FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
                WHERE ur.execution_run_id IN (:ids)""").param("ids", runIds).query().listOfRows()
                .forEach(row -> out.put(((Number) row.get("execution_run_id")).longValue(), row));
        return out;
    }

        public Map<String, Object> forMessage(long messageId) { return find("message_id", messageId); }

    private Map<String, Object> find(String col, long id) {
        return jdbc.sql("""
                SELECT ur.input_tokens, ur.output_tokens, ur.total_tokens, ur.cached_input_tokens, ur.reasoning_tokens, ur.usage_source,
                       cr.total_cost, cr.input_cost, cr.output_cost, cr.currency, cr.cost_basis, cr.pricing_version, cr.pricing_id,
                       cr.input_rate_per_token, cr.output_rate_per_token, cr.long_context_applied
                FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
                WHERE ur.%s = ?""".formatted(col)).param(id).query().listOfRows().stream().findFirst().orElse(null);
    }

    public static String label(UsageSource s) {
        return switch (s) {
            case PROVIDER -> "provider-reported";
            case ESTIMATED -> "estimated";
            case DEMO -> "demo";
        };
    }

    public static BigDecimal zeroIfNull(BigDecimal b) { return b == null ? BigDecimal.ZERO : b; }
}
