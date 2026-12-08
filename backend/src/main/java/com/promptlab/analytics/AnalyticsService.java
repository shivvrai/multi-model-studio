package com.promptlab.analytics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

/** All figures come straight from usage_records / cost_records. Spend is an estimate from token counts × configured rates. */
@Service
public class AnalyticsService {
    private final JdbcClient jdbc;

    public AnalyticsService(JdbcClient jdbc) { this.jdbc = jdbc; }

    public record Range(LocalDate from, LocalDate to, String basis) {}

    static final java.util.List<String> BASES = java.util.List.of("ALL", "LIVE", "PROVIDER_USAGE", "ESTIMATED_USAGE", "DEMO");

    private Map<String, Object> params(long ws, Range r) {
        Map<String, Object> p = new HashMap<>();
        p.put("ws", ws);
        p.put("from", (r.from() == null ? LocalDate.of(2000, 1, 1) : r.from()).atStartOfDay().atOffset(ZoneOffset.UTC));
        p.put("to", (r.to() == null ? LocalDate.of(2999, 1, 1) : r.to().plusDays(1)).atStartOfDay().atOffset(ZoneOffset.UTC));
        String basis = r.basis() == null || r.basis().isBlank() ? "ALL" : r.basis().trim().toUpperCase();
        if (!BASES.contains(basis)) {
            throw com.promptlab.common.ApiException.badRequest("Unknown basis '" + r.basis() + "'. Use one of " + BASES);
        }
        p.put("basis", basis);
        return p;
    }

    private static final String FROM = """
             FROM usage_records ur
             JOIN users u ON u.id = ur.user_id
             JOIN models m ON m.id = ur.model_id
             LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
             LEFT JOIN prompts p ON p.id = ur.prompt_id
             LEFT JOIN execution_runs xr ON xr.id = ur.execution_run_id
             LEFT JOIN experiments xe ON xe.id = xr.experiment_id
             WHERE u.workspace_id = :ws AND ur.created_at >= :from AND ur.created_at < :to
               AND (:basis = 'ALL'
                    OR (:basis = 'DEMO' AND ur.usage_source = 'DEMO')
                    OR (:basis = 'LIVE' AND ur.usage_source <> 'DEMO')
                    OR (:basis = 'PROVIDER_USAGE' AND ur.usage_source = 'PROVIDER')
                    OR (:basis = 'ESTIMATED_USAGE' AND ur.usage_source = 'ESTIMATED')
                    OR cr.cost_basis = :basis)
            """;

    public Map<String, Object> summary(long ws, Range r) {
        Map<String, Object> p = params(ws, r);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", jdbc.sql("""
                SELECT count(*) AS executions,
                       count(ur.execution_run_id) FILTER (WHERE xe.source = 'PLAYGROUND') AS playground_runs,
                       count(ur.message_id) AS chat_turns,
                       count(ur.execution_run_id) FILTER (WHERE xe.source = 'EVAL') AS eval_runs,
                       count(ur.judge_eval_run_id) + count(ur.judge_arena_turn_id) AS judge_calls,
                       count(ur.arena_reply_id) AS compare_chat_answers,
                       count(ur.other_origin) FILTER (WHERE ur.other_origin = 'PROMPT_IMPROVEMENT') AS prompt_improvement_calls,
                       count(ur.other_origin) FILTER (WHERE ur.other_origin = 'HEALTH_CHECK') AS health_check_calls,
                       count(ur.other_origin) FILTER (WHERE ur.other_origin = 'MEMORY_EXTRACTION') AS memory_extraction_calls,
                       count(ur.ask_message_id) AS finance_ask_calls,
                       COALESCE(sum(ur.input_tokens),0) AS input_tokens,
                       COALESCE(sum(ur.output_tokens),0) AS output_tokens,
                       COALESCE(sum(ur.total_tokens),0) AS total_tokens,
                       COALESCE(sum(cr.total_cost),0) AS estimated_spend,
                       COALESCE(sum(cr.total_cost) FILTER (WHERE cr.cost_basis = 'PROVIDER_USAGE'),0) AS spend_from_provider_usage,
                       COALESCE(sum(cr.total_cost) FILTER (WHERE cr.cost_basis = 'ESTIMATED_USAGE'),0) AS spend_from_estimated_usage,
                       COALESCE(sum(cr.total_cost) FILTER (WHERE cr.cost_basis = 'DEMO'),0) AS demo_spend
                """ + FROM).params(p).query().singleRow());
        out.put("failedRuns", jdbc.sql("""
                SELECT count(*) FROM execution_runs r JOIN experiments e ON e.id = r.experiment_id JOIN users u ON u.id = e.user_id
                WHERE u.workspace_id = :ws AND r.status IN ('FAILED','TIMEOUT') AND r.created_at >= :from AND r.created_at < :to
                  AND (:basis = 'ALL'
                       OR (:basis = 'DEMO' AND r.is_demo)
                       OR (:basis IN ('LIVE','PROVIDER_USAGE','ESTIMATED_USAGE') AND NOT r.is_demo))""")
                .params(p).query(Long.class).single());
        out.put("byModel", jdbc.sql("""
                SELECT m.id AS model_id, m.provider_code, m.model_identifier, m.display_name, count(*) AS executions,
                       sum(ur.input_tokens) AS input_tokens, sum(ur.output_tokens) AS output_tokens, sum(ur.total_tokens) AS total_tokens,
                       COALESCE(sum(cr.total_cost),0) AS estimated_spend
                """ + FROM + " GROUP BY m.id ORDER BY estimated_spend DESC, executions DESC").params(p).query().listOfRows());
        out.put("byPrompt", jdbc.sql("""
                SELECT p.id AS prompt_id,
                       CASE WHEN p.id IS NOT NULL THEN p.name WHEN ur.message_id IS NOT NULL THEN 'Shared Context chat'
                            WHEN ur.judge_eval_run_id IS NOT NULL THEN 'LLM-as-judge (evals)'
                            WHEN ur.arena_reply_id IS NOT NULL THEN 'Compare chat'
                            WHEN ur.judge_arena_turn_id IS NOT NULL THEN 'LLM-as-judge (compare chat)'
                            WHEN ur.other_origin = 'PROMPT_IMPROVEMENT' THEN 'Prompt improvement (suggest fix)'
                            WHEN ur.other_origin = 'HEALTH_CHECK' THEN 'Model health check'
                            WHEN ur.other_origin = 'MEMORY_EXTRACTION' THEN 'Memory extraction'
                            WHEN ur.ask_message_id IS NOT NULL THEN 'Finance Ask chat'
                            ELSE 'Ad-hoc playground prompts' END AS prompt_name,
                       count(*) AS executions, sum(ur.total_tokens) AS total_tokens, COALESCE(sum(cr.total_cost),0) AS estimated_spend
                """ + FROM + " GROUP BY 1, 2 ORDER BY estimated_spend DESC, executions DESC").params(p).query().listOfRows());
        out.put("daily", jdbc.sql("""
                SELECT to_char(date_trunc('day', ur.created_at AT TIME ZONE 'UTC'), 'YYYY-MM-DD') AS day, count(*) AS executions,
                       sum(ur.total_tokens) AS total_tokens, COALESCE(sum(cr.total_cost),0) AS estimated_spend
                """ + FROM + " GROUP BY 1 ORDER BY 1").params(p).query().listOfRows());
        out.put("bySource", jdbc.sql("""
                SELECT ur.usage_source, count(*) AS executions, sum(ur.total_tokens) AS total_tokens, COALESCE(sum(cr.total_cost),0) AS estimated_spend
                """ + FROM + " GROUP BY 1 ORDER BY 1").params(p).query().listOfRows());
        out.put("recent", jdbc.sql("""
                SELECT ur.id AS usage_id, ur.created_at, u.display_name AS user_name, m.provider_code, m.model_identifier,
                       CASE WHEN ur.judge_eval_run_id IS NOT NULL OR ur.judge_arena_turn_id IS NOT NULL THEN 'JUDGE'
                            WHEN xe.source = 'EVAL' THEN 'EVAL' WHEN ur.arena_reply_id IS NOT NULL THEN 'COMPARE_CHAT'
                            WHEN ur.execution_run_id IS NOT NULL THEN 'PLAYGROUND'
                            WHEN ur.ask_message_id IS NOT NULL THEN 'ASK_CHAT'
                            WHEN ur.other_origin IS NOT NULL THEN ur.other_origin ELSE 'CHAT' END AS kind,
                       COALESCE((SELECT t.session_id FROM arena_replies ar JOIN arena_turns t ON t.id = ar.turn_id WHERE ar.id = ur.arena_reply_id),
                                (SELECT t.session_id FROM arena_turns t WHERE t.id = ur.judge_arena_turn_id)) AS compare_session_id,
                       xr.experiment_id AS experiment_id,
                       COALESCE(ur.judge_eval_run_id, xe.eval_run_id) AS eval_run_id,
                       (SELECT cm.thread_id FROM conversation_messages cm WHERE cm.id = ur.message_id) AS thread_id,
                       CASE WHEN ur.judge_eval_run_id IS NOT NULL THEN 'LLM-as-judge (evals)'
                            WHEN ur.judge_arena_turn_id IS NOT NULL THEN 'LLM-as-judge (compare chat)'
                            WHEN ur.arena_reply_id IS NOT NULL THEN 'Compare chat'
                            WHEN ur.other_origin = 'PROMPT_IMPROVEMENT' THEN 'Prompt improvement (suggest fix)'
                            WHEN ur.other_origin = 'HEALTH_CHECK' THEN 'Model health check'
                            WHEN ur.other_origin = 'MEMORY_EXTRACTION' THEN 'Memory extraction' ELSE COALESCE(p.name, 'Finance Ask chat') END AS prompt_name,
                       ur.input_tokens, ur.output_tokens, ur.total_tokens, ur.usage_source,
                       cr.total_cost, cr.cost_basis, cr.pricing_version
                """ + FROM + " ORDER BY ur.created_at DESC, ur.id DESC LIMIT 25").params(p).query().listOfRows());
        out.put("disclaimer", "Spend is estimated from token counts × the pricing version stored with each call. "
                + "It is not a provider invoice. DEMO rows are simulated and were never billed.");
        return out;
    }

    public Map<String, Object> dashboard(long ws, long userId) {
        Map<String, Object> p = Map.of("ws", ws, "uid", userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prompts", jdbc.sql("SELECT count(*) FILTER (WHERE status='APPROVED') AS approved, count(*) FILTER (WHERE status='DRAFT') AS drafts FROM prompts WHERE workspace_id = :ws").params(p).query().singleRow());
        out.put("myExperiments", jdbc.sql("SELECT count(*) FROM experiments WHERE user_id = :uid AND source = 'PLAYGROUND'").params(p).query(Long.class).single());
        out.put("myThreads", jdbc.sql("SELECT count(*) FROM conversation_threads WHERE owner_id = :uid AND NOT archived").params(p).query(Long.class).single());
        out.put("visibleMemories", jdbc.sql("SELECT count(*) FROM memories m WHERE m.active AND m.workspace_id = :ws AND (m.owner_id = :uid OR m.scope IN ('WORKSPACE') OR (m.scope='PROJECT' AND m.project_id IN (SELECT project_id FROM project_members WHERE user_id = :uid)))").params(p).query(Long.class).single());
        out.put("myUsage", jdbc.sql("SELECT count(*) AS executions, COALESCE(sum(ur.total_tokens),0) AS total_tokens, COALESCE(sum(cr.total_cost),0) AS estimated_spend FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id WHERE ur.user_id = :uid").params(p).query().singleRow());
        out.put("recentExperiments", jdbc.sql("SELECT id, title, execution_mode, created_at FROM experiments WHERE user_id = :uid AND source = 'PLAYGROUND' ORDER BY created_at DESC LIMIT 5").params(p).query().listOfRows());
        out.put("recentThreads", jdbc.sql("SELECT id, title, updated_at FROM conversation_threads WHERE owner_id = :uid AND NOT archived ORDER BY updated_at DESC LIMIT 5").params(p).query().listOfRows());
        return out;
    }
}
