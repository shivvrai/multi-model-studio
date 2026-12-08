package com.promptlab.experiments;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class ExperimentRepository {
    private final JdbcClient jdbc;

    public ExperimentRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public record ExperimentRow(long id, long userId, String userName, Long promptId, String promptName, Long promptVersionId,
                                Integer promptVersionNumber, String title, String systemSnapshot, String templateSnapshot,
                                String resolvedPrompt, JsonNode variableValues, String outputFormat, JsonNode outputSchema,
                                String executionMode, String responseDetail, OffsetDateTime createdAt) {
        public ExperimentRow(long id, long userId, String userName, Long promptId, String promptName, Long promptVersionId,
                             Integer promptVersionNumber, String title, String systemSnapshot, String templateSnapshot,
                             String resolvedPrompt, JsonNode variableValues, String outputFormat, JsonNode outputSchema,
                             String executionMode, OffsetDateTime createdAt) {
            this(id, userId, userName, promptId, promptName, promptVersionId, promptVersionNumber, title, systemSnapshot,
                    templateSnapshot, resolvedPrompt, variableValues, outputFormat, outputSchema, executionMode,
                    ResponseDetail.MEDIUM.name(), createdAt);
        }
    }

    public record RunRow(long id, long experimentId, long modelId, String providerCode, String modelIdentifier, String modelDisplayName,
                         int attempt, Long retryOfRunId, boolean superseded, String status, boolean demo, String responseText,
                         String errorType, String errorMessage, Integer latencyMs, String structuredOutputMode,
                         String jsonParseStatus, String jsonParseError, boolean jsonExtractedFromFence,
                         String schemaValidationStatus, JsonNode schemaErrors, JsonNode providerMetadata,
                         OffsetDateTime startedAt, OffsetDateTime completedAt, OffsetDateTime createdAt) {}

    static final RowMapper<ExperimentRow> EXP = (rs, i) -> new ExperimentRow(rs.getLong("id"), rs.getLong("user_id"),
            rs.getString("user_name"), (Long) rs.getObject("prompt_id"), rs.getString("prompt_name"),
            (Long) rs.getObject("prompt_version_id"), (Integer) rs.getObject("version_number"), rs.getString("title"),
            rs.getString("system_snapshot"), rs.getString("template_snapshot"), rs.getString("resolved_prompt"),
            Jsons.read(rs.getString("variable_values")), rs.getString("output_format"),
            Optional.ofNullable(rs.getString("output_schema")).map(Jsons::read).orElse(null), rs.getString("execution_mode"),
            rs.getString("response_detail"), rs.getObject("created_at", OffsetDateTime.class));

    static final RowMapper<RunRow> RUN = (rs, i) -> new RunRow(rs.getLong("id"), rs.getLong("experiment_id"), rs.getLong("model_id"),
            rs.getString("provider_code"), rs.getString("model_identifier"), rs.getString("display_name"), rs.getInt("attempt"),
            (Long) rs.getObject("retry_of_run_id"), rs.getBoolean("superseded"), rs.getString("status"), rs.getBoolean("is_demo"),
            rs.getString("response_text"), rs.getString("error_type"), rs.getString("error_message"), (Integer) rs.getObject("latency_ms"),
            rs.getString("structured_output_mode"), rs.getString("json_parse_status"), rs.getString("json_parse_error"),
            rs.getBoolean("json_extracted_from_fence"), rs.getString("schema_validation_status"),
            Optional.ofNullable(rs.getString("schema_errors")).map(Jsons::read).orElse(null),
            Optional.ofNullable(rs.getString("provider_metadata")).map(Jsons::read).orElse(null),
            rs.getObject("started_at", OffsetDateTime.class), rs.getObject("completed_at", OffsetDateTime.class),
            rs.getObject("created_at", OffsetDateTime.class));

    private static final String EXP_SELECT = """
            SELECT e.*, u.display_name AS user_name, p.name AS prompt_name, pv.version_number
            FROM experiments e JOIN users u ON u.id = e.user_id
            LEFT JOIN prompts p ON p.id = e.prompt_id LEFT JOIN prompt_versions pv ON pv.id = e.prompt_version_id
            """;

    public Optional<ExperimentRow> find(long id) {
        return jdbc.sql(EXP_SELECT + " WHERE e.id = ?").param(id).query(EXP).optional();
    }

    public List<RunRow> runs(long experimentId) {
        return jdbc.sql("SELECT r.*, m.display_name FROM execution_runs r JOIN models m ON m.id = r.model_id WHERE r.experiment_id = ? ORDER BY r.id")
                .param(experimentId).query(RUN).list();
    }

    public Optional<RunRow> run(long runId) {
        return jdbc.sql("SELECT r.*, m.display_name FROM execution_runs r JOIN models m ON m.id = r.model_id WHERE r.id = ?")
                .param(runId).query(RUN).optional();
    }

    /** @param evalRunId set when an LLM eval run created the experiment (source EVAL); null for playground experiments */
    public long insertExperiment(long userId, Long promptId, Long versionId, String title, String system, String template, String resolved,
                                 Map<String, String> values, String format, JsonNode schema, String mode, String responseDetail, Long evalRunId) {
        return jdbc.sql("""
                INSERT INTO experiments (user_id, prompt_id, prompt_version_id, title, system_snapshot, template_snapshot, resolved_prompt,
                                         variable_values, output_format, output_schema, execution_mode, response_detail, source, eval_run_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""")
                .param(userId).param(promptId).param(versionId).param(title).param(system).param(template).param(resolved)
                .param(Jsons.jsonb(values)).param(format).param(Jsons.json(schema)).param(mode)
                .param(responseDetail == null ? ResponseDetail.MEDIUM.name() : responseDetail)
                .param(evalRunId == null ? "PLAYGROUND" : "EVAL").param(evalRunId)
                .query(Long.class).single();
    }

    public boolean hasReasoningHistory(long workspaceId, long modelId) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM usage_records ur JOIN users u ON u.id = ur.user_id
                    WHERE u.workspace_id = ? AND ur.model_id = ? AND ur.reasoning_tokens > 0
                )""").param(workspaceId).param(modelId).query(Boolean.class).single();
    }

    public long insertRun(long experimentId, long modelId, String provider, String modelIdentifier, int attempt, Long retryOf, boolean demo) {
        return jdbc.sql("""
                INSERT INTO execution_runs (experiment_id, model_id, provider_code, model_identifier, attempt, retry_of_run_id, status, is_demo)
                VALUES (?,?,?,?,?,?, 'PENDING', ?) RETURNING id""")
                .param(experimentId).param(modelId).param(provider).param(modelIdentifier).param(attempt).param(retryOf).param(demo)
                .query(Long.class).single();
    }

    public void markRunning(long runId) {
        jdbc.sql("UPDATE execution_runs SET status = 'RUNNING', started_at = now() WHERE id = ?").param(runId).update();
    }

    public void markSucceeded(long runId, String text, int latencyMs, String structuredMode, String parseStatus, String parseError,
                              boolean fenced, String schemaStatus, List<String> schemaErrors, Map<String, Object> metadata) {
        jdbc.sql("""
                UPDATE execution_runs SET status = 'SUCCEEDED', response_text = ?, latency_ms = ?, structured_output_mode = ?,
                  json_parse_status = ?, json_parse_error = ?, json_extracted_from_fence = ?, schema_validation_status = ?,
                  schema_errors = ?, provider_metadata = ?, completed_at = now(), error_type = NULL, error_message = NULL
                WHERE id = ?""")
                .param(text).param(latencyMs).param(structuredMode).param(parseStatus).param(parseError).param(fenced)
                .param(schemaStatus).param(Jsons.jsonb(schemaErrors)).param(Jsons.jsonb(metadata)).param(runId).update();
    }

    public void markFailed(long runId, String status, String errorType, String message, int latencyMs, Map<String, Object> metadata) {
        jdbc.sql("""
                UPDATE execution_runs SET status = ?, error_type = ?, error_message = ?, latency_ms = ?, provider_metadata = ?, completed_at = now()
                WHERE id = ?""")
                .param(status).param(errorType).param(message).param(latencyMs).param(Jsons.jsonb(metadata)).param(runId).update();
    }

    /** Marks a run FAILED only if it has not reached a final status yet (used when the runner itself breaks). */
    public void markFailedIfUnfinished(long runId, String errorType, String message) {
        jdbc.sql("""
                UPDATE execution_runs SET status = 'FAILED', error_type = ?, error_message = ?, completed_at = now()
                WHERE id = ? AND status IN ('PENDING','RUNNING')""")
                .param(errorType).param(message).param(runId).update();
    }

    /** @return false when another request already retried this run (two clicks on Retry must not start two attempts) */
    public boolean supersede(long runId) {
        return jdbc.sql("UPDATE execution_runs SET superseded = TRUE WHERE id = ? AND NOT superseded").param(runId).update() == 1;
    }
}
