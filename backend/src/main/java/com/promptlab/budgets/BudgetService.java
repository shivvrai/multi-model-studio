package com.promptlab.budgets;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Monthly spend limits per user or per model (calendar month, UTC). Spend = sum of cost_records.total_cost.
 * In LIVE mode only real spend counts; in DEMO mode the simulated demo spend counts instead, so budgets can be tried
 * without paying. Budgets warn; they never block a run.
 */
@Service
public class BudgetService {
    public enum State { OK, WARNING, EXCEEDED }

    public record Budget(long id, String scope, Long userId, String userName, Long modelId, String modelName,
                         BigDecimal monthlyLimitUsd, int warnPercent, BigDecimal spentUsd, double percentUsed,
                         State state, OffsetDateTime createdAt) {}

    public record Overview(String month, LocalDate monthStart, LocalDate resetsOn, boolean countsDemoSpend,
                           List<Budget> budgets) {}

    /** A budget this run would touch, with spend now and spend after the estimated cost. */
    public record Warning(long budgetId, String scope, String label, BigDecimal monthlyLimitUsd, BigDecimal spentUsd,
                          BigDecimal projectedUsd, State state, State projectedState, String message) {}

    public record Upsert(String scope, Long userId, Long modelId, BigDecimal monthlyLimitUsd, Integer warnPercent) {}

    private static final BigDecimal MAX_LIMIT = BigDecimal.valueOf(1_000_000);

    private final JdbcClient jdbc;
    private final SettingsService settings;

    public BudgetService(JdbcClient jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    static LocalDate monthStart() { return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1); }

    private boolean countsDemo(long ws) { return "DEMO".equals(settings.executionMode(ws)); }

    public Overview overview(AuthUser u) {
        LocalDate start = monthStart();
        boolean demo = countsDemo(u.workspaceId());
        return new Overview(start.toString().substring(0, 7), start, start.plusMonths(1), demo, list(u.workspaceId(), demo));
    }

    public record PersonalSpend(String month, LocalDate monthStart, LocalDate resetsOn, boolean countsDemoSpend,
                                long executions, long inputTokens, long outputTokens, long totalTokens,
                                BigDecimal spentUsd, BigDecimal budgetLimitUsd, Integer warnPercent,
                                BigDecimal remainingUsd, Double percentUsed, Double percentLeft, State state) {}

    /** This calendar month's spend and token usage for the caller alone, plus their personal USER budget if set. */
    public PersonalSpend personalSpend(AuthUser u) {
        LocalDate start = monthStart();
        boolean demo = countsDemo(u.workspaceId());
        OffsetDateTime from = start.atStartOfDay().atOffset(ZoneOffset.UTC);
        Map<String, Object> usageRow = jdbc.sql("""
                SELECT count(*) AS executions,
                       COALESCE(sum(ur.input_tokens), 0) AS input_tokens,
                       COALESCE(sum(ur.output_tokens), 0) AS output_tokens,
                       COALESCE(sum(ur.total_tokens), 0) AS total_tokens,
                       COALESCE(sum(cr.total_cost), 0) AS spent
                FROM usage_records ur
                LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
                WHERE ur.user_id = :uid AND ur.created_at >= :from
                  AND (CASE WHEN :demo THEN ur.usage_source = 'DEMO' ELSE ur.usage_source <> 'DEMO' END)""")
                .param("uid", u.id()).param("from", from).param("demo", demo)
                .query().singleRow();

        long executions = ((Number) usageRow.get("executions")).longValue();
        long inputTokens = ((Number) usageRow.get("input_tokens")).longValue();
        long outputTokens = ((Number) usageRow.get("output_tokens")).longValue();
        long totalTokens = ((Number) usageRow.get("total_tokens")).longValue();
        BigDecimal spent = ((BigDecimal) usageRow.get("spent")).setScale(6, RoundingMode.HALF_UP);

        var budgetRow = jdbc.sql("""
                SELECT monthly_limit_usd, warn_percent FROM budgets
                WHERE workspace_id = ? AND scope = 'USER' AND user_id = ?""")
                .param(u.workspaceId()).param(u.id())
                .query((rs, i) -> Map.entry(rs.getBigDecimal("monthly_limit_usd"), rs.getInt("warn_percent")))
                .optional().orElse(null);

        BigDecimal limit = budgetRow == null ? null : budgetRow.getKey();
        Integer warn = budgetRow == null ? null : budgetRow.getValue();
        BigDecimal remaining = limit == null ? null : limit.subtract(spent).max(BigDecimal.ZERO).setScale(6, RoundingMode.HALF_UP);
        Double pctUsed = limit == null ? null : percent(spent, limit);
        Double pctLeft = pctUsed == null ? null : Math.max(0.0, Math.round((100.0 - pctUsed) * 10.0) / 10.0);
        State st = limit == null ? null : state(spent, limit, warn);
        return new PersonalSpend(start.toString().substring(0, 7), start, start.plusMonths(1), demo,
                executions, inputTokens, outputTokens, totalTokens, spent, limit, warn, remaining, pctUsed, pctLeft, st);
    }

    private List<Budget> list(long ws, boolean demo) {
        Map<Long, BigDecimal> byUser = spend(ws, "ur.user_id", demo);
        Map<Long, BigDecimal> byModel = spend(ws, "ur.model_id", demo);
        return jdbc.sql("""
                SELECT b.*, u.display_name AS user_name, m.display_name AS model_name
                FROM budgets b
                LEFT JOIN users u ON u.id = b.user_id
                LEFT JOIN models m ON m.id = b.model_id
                WHERE b.workspace_id = ?
                ORDER BY b.scope DESC, COALESCE(u.display_name, m.display_name)""")
                .param(ws).query((rs, i) -> {
                    String scope = rs.getString("scope");
                    Long userId = (Long) rs.getObject("user_id", Long.class);
                    Long modelId = (Long) rs.getObject("model_id", Long.class);
                    BigDecimal limit = rs.getBigDecimal("monthly_limit_usd");
                    int warn = rs.getInt("warn_percent");
                    BigDecimal spent = "USER".equals(scope) ? byUser.getOrDefault(userId, BigDecimal.ZERO)
                            : byModel.getOrDefault(modelId, BigDecimal.ZERO);
                    return new Budget(rs.getLong("id"), scope, userId, rs.getString("user_name"), modelId,
                            rs.getString("model_name"), limit, warn, spent.setScale(6, RoundingMode.HALF_UP),
                            percent(spent, limit), state(spent, limit, warn), rs.getObject("created_at", OffsetDateTime.class));
                }).list();
    }

    /** This month's spend grouped by user or model, for users of the workspace. */
    private Map<Long, BigDecimal> spend(long ws, String groupColumn, boolean demo) {
        Map<Long, BigDecimal> out = new HashMap<>();
        jdbc.sql("SELECT " + groupColumn + " AS k, COALESCE(sum(cr.total_cost), 0) AS spent "
                        + "FROM usage_records ur JOIN cost_records cr ON cr.usage_record_id = ur.id "
                        + "JOIN users u ON u.id = ur.user_id "
                        + "WHERE u.workspace_id = :ws AND ur.created_at >= :from "
                        + (demo ? "AND cr.cost_basis = 'DEMO' " : "AND cr.cost_basis <> 'DEMO' ")
                        + "GROUP BY " + groupColumn)
                .param("ws", ws).param("from", monthStart().atStartOfDay().atOffset(ZoneOffset.UTC))
                .query((rs, i) -> Map.entry(rs.getLong("k"), rs.getBigDecimal("spent"))).list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    static double percent(BigDecimal spent, BigDecimal limit) {
        if (limit.signum() <= 0) return 0;
        return spent.multiply(BigDecimal.valueOf(100)).divide(limit, 1, RoundingMode.HALF_UP).doubleValue();
    }

    static State state(BigDecimal spent, BigDecimal limit, int warnPercent) {
        if (spent.compareTo(limit) >= 0) return State.EXCEEDED;
        BigDecimal warnAt = limit.multiply(BigDecimal.valueOf(warnPercent)).divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);
        return spent.compareTo(warnAt) >= 0 ? State.WARNING : State.OK;
    }

    /**
     * Budgets a run by this user on these models would touch, when they are already near or over the limit, or
     * would be after the estimated cost. costByModel holds the expected cost per selected model.
     */
    public List<Warning> warningsFor(AuthUser u, Map<Long, BigDecimal> costByModel) {
        List<Warning> out = new ArrayList<>();
        BigDecimal runTotal = costByModel.values().stream().filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        for (Budget b : list(u.workspaceId(), countsDemo(u.workspaceId()))) {
            BigDecimal extra;
            String label;
            if ("USER".equals(b.scope()) && Objects.equals(b.userId(), u.id())) {
                extra = runTotal;
                label = "Your monthly budget";
            } else if ("MODEL".equals(b.scope()) && costByModel.containsKey(b.modelId())) {
                extra = Objects.requireNonNullElse(costByModel.get(b.modelId()), BigDecimal.ZERO);
                label = b.modelName() + " monthly budget";
            } else continue;
            BigDecimal projected = b.spentUsd().add(extra);
            State after = state(projected, b.monthlyLimitUsd(), b.warnPercent());
            if (after == State.OK) continue;
            String msg = switch (b.state()) {
                case EXCEEDED -> label + " is over its limit: $" + money(b.spentUsd()) + " of $" + money(b.monthlyLimitUsd()) + " spent this month.";
                case WARNING -> label + " is at " + b.percentUsed() + "% ($" + money(b.spentUsd()) + " of $" + money(b.monthlyLimitUsd()) + ").";
                case OK -> label + " would reach " + percent(projected, b.monthlyLimitUsd()) + "% after this run ($"
                        + money(projected) + " of $" + money(b.monthlyLimitUsd()) + ").";
            };
            out.add(new Warning(b.id(), b.scope(), label, b.monthlyLimitUsd(), b.spentUsd(),
                    projected.setScale(6, RoundingMode.HALF_UP), b.state(), after, msg));
        }
        return out;
    }

    private static String money(BigDecimal v) {
        return v.compareTo(BigDecimal.ONE) >= 0 ? v.setScale(2, RoundingMode.HALF_UP).toPlainString()
                : v.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    public Budget create(AuthUser u, Upsert r) {
        if (r == null) throw ApiException.badRequest("Request body is required");
        String scope = r.scope() == null ? "" : r.scope().trim().toUpperCase();
        BigDecimal limit = validLimit(r.monthlyLimitUsd());
        int warn = validWarn(r.warnPercent());
        Long userId = null, modelId = null;
        switch (scope) {
            case "USER" -> {
                if (r.userId() == null) throw ApiException.badRequest("userId is required for a USER budget");
                boolean ok = jdbc.sql("SELECT count(*) FROM users WHERE id = ? AND workspace_id = ?")
                        .param(r.userId()).param(u.workspaceId()).query(Long.class).single() > 0;
                if (!ok) throw ApiException.notFound("User " + r.userId());
                userId = r.userId();
            }
            case "MODEL" -> {
                if (r.modelId() == null) throw ApiException.badRequest("modelId is required for a MODEL budget");
                boolean ok = jdbc.sql("SELECT count(*) FROM models WHERE id = ?").param(r.modelId()).query(Long.class).single() > 0;
                if (!ok) throw ApiException.notFound("Model " + r.modelId());
                modelId = r.modelId();
            }
            default -> throw ApiException.badRequest("scope must be USER or MODEL");
        }
        boolean dup = jdbc.sql("SELECT count(*) FROM budgets WHERE workspace_id = ? AND scope = ? AND "
                        + ("USER".equals(scope) ? "user_id" : "model_id") + " = ?")
                .param(u.workspaceId()).param(scope).param("USER".equals(scope) ? userId : modelId)
                .query(Long.class).single() > 0;
        if (dup) throw ApiException.conflict("A budget for this " + scope.toLowerCase() + " already exists; edit it instead");
        long id = jdbc.sql("""
                INSERT INTO budgets (workspace_id, scope, user_id, model_id, monthly_limit_usd, warn_percent, created_by)
                VALUES (?,?,?,?,?,?,?) RETURNING id""")
                .param(u.workspaceId()).param(scope).param(userId).param(modelId).param(limit).param(warn).param(u.id())
                .query(Long.class).single();
        return find(u, id);
    }

    public Budget update(AuthUser u, long id, Upsert r) {
        find(u, id);
        if (r == null) throw ApiException.badRequest("Request body is required");
        if (r.monthlyLimitUsd() != null)
            jdbc.sql("UPDATE budgets SET monthly_limit_usd = ?, updated_at = now() WHERE id = ?").param(validLimit(r.monthlyLimitUsd())).param(id).update();
        if (r.warnPercent() != null)
            jdbc.sql("UPDATE budgets SET warn_percent = ?, updated_at = now() WHERE id = ?").param(validWarn(r.warnPercent())).param(id).update();
        return find(u, id);
    }

    public void delete(AuthUser u, long id) {
        find(u, id);
        jdbc.sql("DELETE FROM budgets WHERE id = ?").param(id).update();
    }

    private Budget find(AuthUser u, long id) {
        return list(u.workspaceId(), countsDemo(u.workspaceId())).stream().filter(b -> b.id() == id).findFirst()
                .orElseThrow(() -> ApiException.notFound("Budget " + id));
    }

    private static BigDecimal validLimit(BigDecimal v) {
        if (v == null) throw ApiException.badRequest("monthlyLimitUsd is required");
        if (v.signum() <= 0) throw ApiException.badRequest("monthlyLimitUsd must be greater than 0");
        if (v.compareTo(MAX_LIMIT) > 0) throw ApiException.badRequest("monthlyLimitUsd must be at most 1,000,000");
        if (v.scale() > 8) v = v.setScale(8, RoundingMode.HALF_UP);
        if (v.signum() <= 0) throw ApiException.badRequest("monthlyLimitUsd is too small (minimum $0.00000001)");
        return v;
    }

    private static int validWarn(Integer v) {
        if (v == null) return 80;
        if (v < 1 || v > 100) throw ApiException.badRequest("warnPercent must be between 1 and 100");
        return v;
    }
}
