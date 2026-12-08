package com.promptlab.experiments;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.Role;
import com.promptlab.common.ApiException;
import com.promptlab.common.PageResponse;
import com.promptlab.common.SseStreams;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.prompts.PromptService;
import com.promptlab.prompts.PromptVariable;
import com.promptlab.providers.ModelAdapter;
import com.promptlab.usage.UsageService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class ExperimentService {
    public static final int MAX_MODELS = 6;

    private final ExperimentRepository repo;
    private final ExperimentRunner runner;
    private final PromptService prompts;
    private final ModelRegistryService models;
    private final JsonValidationService json;
    private final SettingsService settings;
    private final UsageService usage;
    private final ExecutorService executor;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;

    public ExperimentService(ExperimentRepository repo, ExperimentRunner runner, PromptService prompts, ModelRegistryService models,
                             JsonValidationService json, SettingsService settings, UsageService usage,
                             ExecutorService modelCallExecutor, TransactionTemplate tx, JdbcClient jdbc) {
        this.repo = repo;
        this.runner = runner;
        this.prompts = prompts;
        this.models = models;
        this.json = json;
        this.settings = settings;
        this.usage = usage;
        this.executor = modelCallExecutor;
        this.tx = tx;
        this.jdbc = jdbc;
    }

    public record CreateRequest(String title, Long promptId, Integer versionNumber, String systemInstructions, String userTemplate,
                                List<PromptVariable> variables, Map<String, String> values, List<Long> modelIds,
                                String outputFormat, JsonNode outputSchema, String responseDetail) {
        public CreateRequest(String title, Long promptId, Integer versionNumber, String systemInstructions, String userTemplate,
                             List<PromptVariable> variables, Map<String, String> values, List<Long> modelIds,
                             String outputFormat, JsonNode outputSchema) {
            this(title, promptId, versionNumber, systemInstructions, userTemplate, variables, values, modelIds,
                    outputFormat, outputSchema, null);
        }
    }

    public record RunView(long id, long modelId, String providerCode, String modelIdentifier, String modelDisplayName, int attempt,
                          Long retryOfRunId, boolean superseded, String status, boolean demo, String responseText, String errorType,
                          String errorMessage, Integer latencyMs, String structuredOutputMode, String jsonParseStatus,
                          String jsonParseError, boolean jsonExtractedFromCodeFence, String schemaValidationStatus,
                          JsonNode schemaErrors, JsonNode providerMetadata, Map<String, Object> usage, Map<String, Object> cost,
                          Object startedAt, Object completedAt, Double confidence, Integer myVote, String myComment) {}

    public record ExperimentView(long id, String title, long userId, String userName, Long promptId, String promptName,
                                 Long promptVersionId, Integer promptVersionNumber,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String systemSnapshot,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String templateSnapshot,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String resolvedPrompt,
                                 JsonNode variableValues, String outputFormat, JsonNode outputSchema,
                                 String executionMode, String responseDetail, Object createdAt, List<RunView> runs, boolean complete) {}

    // ------------------------------------------------------------------ create & run

    private record PreparedExperiment(long experimentId, List<Long> runIds) {}

    public ExperimentView create(AuthUser u, CreateRequest r, boolean wait) {
        return create(u, r, wait, null);
    }

    /** Used by LLM evals: runs one test case on every model and blocks until the runs finish. Tagged so history leaves it out. */
    public ExperimentView createForEval(AuthUser u, CreateRequest r, long evalRunId) {
        return create(u, r, true, evalRunId);
    }

    private ExperimentView create(AuthUser u, CreateRequest r, boolean wait, Long evalRunId) {
        PreparedExperiment created = createExperimentRecords(u, r, evalRunId);
        List<CompletableFuture<Void>> futures = created.runIds().stream()
                .map(id -> CompletableFuture.runAsync(() -> runner.execute(id, u.workspaceId()), executor)).toList();
        if (wait) awaitAll(futures, u.workspaceId());
        return get(u, created.experimentId());
    }

    /** Starts all selected models concurrently and streams SSE events per model until completion or client cancel. */
    public SseEmitter streamExperiment(AuthUser u, CreateRequest r) {
        PreparedExperiment created = createExperimentRecords(u, r, null);
        ExperimentView initial = get(u, created.experimentId());
        int timeoutSec = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        SseStreams.Session sse = new SseStreams.Session((timeoutSec + 30L) * 1000L);

        executor.submit(() -> {
            try {
                Map<String, Object> initEv = new LinkedHashMap<>();
                initEv.put("type", "init");
                initEv.put("experiment", initial);
                sse.send(initEv);

                List<CompletableFuture<Void>> futures = created.runIds().stream()
                        .map(runId -> CompletableFuture.runAsync(
                                () -> streamSingleRun(runId, u.workspaceId(), u.id(), sse), executor))
                        .toList();
                awaitAll(futures, u.workspaceId());

                if (!sse.isClosed()) {
                    Map<String, Object> doneAll = new LinkedHashMap<>();
                    doneAll.put("type", "complete");
                    doneAll.put("experimentId", created.experimentId());
                    sse.send(doneAll);
                }
            } finally {
                sse.complete();
            }
        });
        return sse.emitter();
    }

    public SseEmitter retryStream(AuthUser u, long runId) {
        long newId = createRetryRecord(u, runId);
        int timeoutSec = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        SseStreams.Session sse = new SseStreams.Session((timeoutSec + 30L) * 1000L);

        executor.submit(() -> {
            try {
                RunView started = toView(repo.run(newId).orElseThrow(), u.id());
                Map<String, Object> initEv = new LinkedHashMap<>();
                initEv.put("type", "init");
                initEv.put("run", started);
                sse.send(initEv);

                streamSingleRun(newId, u.workspaceId(), u.id(), sse);

                if (!sse.isClosed()) {
                    Map<String, Object> doneAll = new LinkedHashMap<>();
                    doneAll.put("type", "complete");
                    doneAll.put("runId", newId);
                    sse.send(doneAll);
                }
            } finally {
                sse.complete();
            }
        });
        return sse.emitter();
    }

    private void streamSingleRun(long runId, long workspaceId, long userId, SseStreams.Session sse) {
        ExperimentRepository.RunRow run = repo.run(runId).orElseThrow();
        long modelId = run.modelId();
        AtomicReference<Integer> ttftRef = new AtomicReference<>();

        ModelAdapter.StreamListener listener = new ModelAdapter.StreamListener() {
            @Override
            public void onFirstToken(int ttftMs) {
                ttftRef.compareAndSet(null, ttftMs);
            }

            @Override
            public void onDelta(String text) {
                if (sse.isClosed() || text == null || text.isEmpty()) return;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("modelId", modelId);
                ev.put("runId", runId);
                ev.put("type", "delta");
                ev.put("text", text);
                if (ttftRef.get() != null) ev.put("ttftMs", ttftRef.get());
                sse.send(ev);
            }
        };

        runner.executeStreaming(runId, workspaceId, listener, sse.cancellation());
        if (sse.isClosed()) return;

        RunView finalRun = toView(repo.run(runId).orElseThrow(), userId);
        Integer ttft = ttftRef.get();
        if (ttft == null && finalRun.providerMetadata() != null && finalRun.providerMetadata().hasNonNull("ttftMs")) {
            ttft = finalRun.providerMetadata().path("ttftMs").asInt();
        }
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("modelId", modelId);
        ev.put("runId", runId);
        if ("SUCCEEDED".equals(finalRun.status())) {
            ev.put("type", "done");
            ev.put("text", finalRun.responseText());
            ev.put("usage", finalRun.usage());
            ev.put("latencyMs", finalRun.latencyMs());
            ev.put("cost", finalRun.cost());
        } else {
            ev.put("type", "error");
            ev.put("text", finalRun.errorMessage());
            ev.put("usage", finalRun.usage());
            ev.put("latencyMs", finalRun.latencyMs());
            ev.put("cost", finalRun.cost());
            ev.put("errorType", finalRun.errorType());
            ev.put("errorMessage", finalRun.errorMessage());
        }
        if (ttft != null) ev.put("ttftMs", ttft);
        ev.put("run", finalRun);
        sse.send(ev);
    }

    /** A validated run request: the selected models and the resolved prompt, with the same checks as a real run. */
    public record Plan(List<ModelInfo> selected, Long promptId, Long versionId, String title,
                       PromptService.ResolvedPrompt resolved, String template, String format, JsonNode schema,
                       ResponseDetail responseDetail) {}

    private PreparedExperiment createExperimentRecords(AuthUser u, CreateRequest r, Long evalRunId) {
        Plan pl = plan(u, r);
        List<ModelInfo> selected = pl.selected();
        Long promptId = pl.promptId(), versionId = pl.versionId();
        String template = pl.template(), format = pl.format(), title = pl.title();
        String detail = pl.responseDetail().name();
        JsonNode schema = pl.schema();
        PromptService.ResolvedPrompt resolved = pl.resolved();

        String mode = settings.executionMode(u.workspaceId());
        boolean demo = mode.equals("DEMO");
        final Long fPromptId = promptId, fVersionId = versionId;
        final String fFormat = format, fTitle = title.length() > 200 ? title.substring(0, 200) : title;
        final JsonNode fSchema = schema;
        return tx.execute(s -> {
            long expId = repo.insertExperiment(u.id(), fPromptId, fVersionId, fTitle, resolved.system(), template, resolved.user(),
                    resolved.values(), fFormat, fSchema, mode, detail, evalRunId);
            List<Long> runIds = new ArrayList<>();
            for (ModelInfo m : selected) runIds.add(repo.insertRun(expId, m.id(), m.providerCode(), m.modelIdentifier(), 1, null, demo));
            return new PreparedExperiment(expId, runIds);
        });
    }


    /** Validates a run request (roles, prompt status, version, models, format, schema, variables) without saving it. */
    public Plan plan(AuthUser u, CreateRequest r) {
        if (r == null) throw ApiException.badRequest("Request body is required");
        if (r.modelIds() != null && r.modelIds().stream().anyMatch(Objects::isNull))
            throw ApiException.badRequest("Model id must not be null");
        List<Long> modelIds = r.modelIds() == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(r.modelIds()));
        if (modelIds.isEmpty()) throw ApiException.badRequest("Select at least one model (two or more to compare)");
        if (modelIds.size() > MAX_MODELS) throw ApiException.badRequest("Select at most " + MAX_MODELS + " models");
        List<ModelInfo> selected = new ArrayList<>();
        for (Long id : modelIds) {
            // a model without a price still runs; its cost shows as "price not set" until an admin adds one
            selected.add(models.requireUsable(id));
        }

        Long promptId = null, versionId = null;
        String system, template, format, title;
        List<PromptVariable> vars;
        JsonNode schema;
        if (r.promptId() != null) {
            PromptService.Prompt p = prompts.get(u, r.promptId());
            if (!p.canExecute()) {
                throw ApiException.forbidden(switch (p.status()) {
                    case ARCHIVED -> "Archived prompts cannot be executed";
                    case APPROVED -> "You don't have permission to run prompts (requires Admin, Prompt Creator, Prompt Writer, or Consumer). Ask an admin to grant permission in Team & Roles.";
                    default -> "You don't have permission to run this draft prompt (requires Admin, Prompt Writer, or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.";
                });
            }
            // approval covers the current version only: users who cannot edit the prompt (consumers) may not run older versions
            if (r.versionNumber() != null && !p.canEdit() && p.currentVersion() != null
                    && r.versionNumber() != p.currentVersion().versionNumber())
                throw ApiException.forbidden("You don't have permission to run older prompt versions (requires Admin, Prompt Writer, or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.");
            PromptService.Version v = r.versionNumber() == null ? p.currentVersion() : prompts.versionOf(u, p.id(), r.versionNumber());
            promptId = p.id();
            versionId = v.id();
            system = v.systemInstructions();
            template = v.userTemplate();
            vars = v.variables();
            String reqFmt = r.outputFormat() == null ? null : r.outputFormat().toUpperCase();
            JsonNode reqSchema = r.outputSchema() != null && !r.outputSchema().isNull() ? r.outputSchema() : null;
            boolean canOverride = u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER);
            if (!canOverride) {
                boolean fmtChanged = reqFmt != null && !reqFmt.equals(v.outputFormat());
                boolean schemaChanged = (reqSchema != null && !Objects.equals(reqSchema, v.outputSchema()))
                        || (reqFmt != null && v.outputSchema() != null && reqSchema == null);
                if (fmtChanged || schemaChanged) {
                    throw ApiException.forbidden("You don't have permission to override a prompt's output format or schema (requires Admin, Prompt Creator, or Prompt Writer). Ask an admin to grant permission in Team & Roles.");
                }
                format = v.outputFormat();
                schema = v.outputSchema();
            } else {
                format = reqFmt != null ? reqFmt : v.outputFormat();
                if (reqSchema != null) {
                    schema = reqSchema;
                } else {
                    schema = (reqFmt != null && !reqFmt.equals(v.outputFormat())) ? null : v.outputSchema();
                }
            }
            title = r.title() != null && !r.title().isBlank() ? r.title() : p.name() + " v" + v.versionNumber();
        } else {
            if (!u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER))
                throw ApiException.forbidden("You don't have permission to run ad-hoc prompts (requires Admin, Prompt Creator, or Prompt Writer). Ask an admin to grant permission in Team & Roles.");
            if (r.userTemplate() == null || r.userTemplate().isBlank()) throw ApiException.badRequest("userTemplate is required");
            system = r.systemInstructions() == null ? "" : r.systemInstructions();
            template = r.userTemplate();
            vars = r.variables() == null ? List.of() : r.variables();
            format = r.outputFormat() == null ? "TEXT" : r.outputFormat().toUpperCase();
            schema = r.outputSchema();
            title = r.title() != null && !r.title().isBlank() ? r.title()
                    : "Ad-hoc: " + (template.length() > 60 ? template.substring(0, 60) + "…" : template);
        }
        if (!format.equals("TEXT") && !format.equals("JSON")) throw ApiException.badRequest("outputFormat must be TEXT or JSON");
        if (schema != null && schema.isNull()) schema = null;
        if (schema != null && !format.equals("JSON")) throw ApiException.badRequest("A JSON Schema requires outputFormat JSON");
        if (schema != null) json.requireValidSchema(schema);
        ResponseDetail detail = ResponseDetail.parse(r.responseDetail());
        PromptService.ResolvedPrompt resolved = prompts.resolve(u, system, template, vars, r.values());
        return new Plan(selected, promptId, versionId, title, resolved, template, format, schema, detail);
    }

    public RunView retry(AuthUser u, long runId, boolean wait) {
        long newId = createRetryRecord(u, runId);
        CompletableFuture<Void> f = CompletableFuture.runAsync(() -> runner.execute(newId, u.workspaceId()), executor);
        if (wait) awaitAll(List.of(f), u.workspaceId());
        return toView(repo.run(newId).orElseThrow(), u.id());
    }

    private long createRetryRecord(AuthUser u, long runId) {
        ExperimentRepository.RunRow run = repo.run(runId).orElseThrow(() -> ApiException.notFound("Run"));
        ExperimentView exp = get(u, run.experimentId());
        if (exp.userId() != u.id() && !u.isAdmin()) throw ApiException.forbidden("Only the experiment owner can retry its runs");
        if (run.superseded()) throw ApiException.conflict("This run was already retried; retry the latest attempt");
        if (!run.status().equals("FAILED") && !run.status().equals("TIMEOUT"))
            throw ApiException.conflict("Only FAILED or TIMEOUT runs can be retried (status is " + run.status() + ")");
        models.requireUsable(run.modelId()); // the key may no longer offer it, or an admin switched it off
        boolean demo = settings.executionMode(u.workspaceId()).equals("DEMO");
        return Objects.requireNonNull(tx.execute(s -> {
            if (!repo.supersede(runId)) throw ApiException.conflict("This run was already retried; retry the latest attempt");
            return repo.insertRun(run.experimentId(), run.modelId(), run.providerCode(), run.modelIdentifier(), run.attempt() + 1, runId, demo);
        }));
    }

    private void awaitAll(List<CompletableFuture<Void>> futures, long workspaceId) {
        int timeout = settings.getInt(workspaceId, "execution.timeout_seconds", 60) + 15;
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(timeout, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // results are persisted per run; the caller sees whatever state each run reached
        }
    }

    // ------------------------------------------------------------------ queries

    public boolean canViewAll(AuthUser u) { return u.hasAny(Role.ADMIN, Role.ANALYST); }

    public ExperimentView get(AuthUser u, long id) {
        ExperimentRepository.ExperimentRow e = repo.find(id).orElseThrow(() -> ApiException.notFound("Experiment"));
        if (e.userId() != u.id() && !canViewAll(u)) throw ApiException.notFound("Experiment");
        List<ExperimentRepository.RunRow> rows = repo.runs(id);
        List<Long> runIds = rows.stream().map(ExperimentRepository.RunRow::id).toList();
        // one query for every run's usage and cost instead of one per run (this view is polled every second)
        Map<Long, Map<String, Object>> usageByRun = usage.forRuns(runIds);
        Map<Long, RatingRow> ratingsByRun = myRatings(u.id(), runIds);
        List<RunView> runs = rows.stream().map(r -> toView(r, usageByRun.get(r.id()), ratingsByRun.get(r.id()))).toList();
        boolean complete = runs.stream().noneMatch(r -> r.status().equals("PENDING") || r.status().equals("RUNNING"));
        if (u.isConsumerOnly()) {
            return new ExperimentView(e.id(), e.title(), e.userId(), e.userName(), e.promptId(), e.promptName(), e.promptVersionId(),
                    e.promptVersionNumber(), null, null, null, e.variableValues(),
                    e.outputFormat(), e.outputSchema(), e.executionMode(), e.responseDetail(), e.createdAt(), runs, complete);
        }
        return new ExperimentView(e.id(), e.title(), e.userId(), e.userName(), e.promptId(), e.promptName(), e.promptVersionId(),
                e.promptVersionNumber(), e.systemSnapshot(), e.templateSnapshot(), e.resolvedPrompt(), e.variableValues(),
                e.outputFormat(), e.outputSchema(), e.executionMode(), e.responseDetail(), e.createdAt(), runs, complete);
    }

    /** Consumer/Ask detail view: always sanitizes prompt internals for pure consumers and sorts answer cards by confidence. */
    public ExperimentView getForAsk(AuthUser u, long id) {
        ExperimentView view = get(u, id);
        return new ExperimentView(view.id(), view.title(), view.userId(), view.userName(), view.promptId(), view.promptName(),
                view.promptVersionId(), view.promptVersionNumber(), view.systemSnapshot(), view.templateSnapshot(),
                view.resolvedPrompt(), view.variableValues(), view.outputFormat(), view.outputSchema(), view.executionMode(),
                view.responseDetail(), view.createdAt(), AskAnswerSupport.sortRunsForAsk(view.runs()), view.complete());
    }

    /** Records or clears thumbs up (1) / thumbs down (-1) feedback + optional 500-char comment on a finished run. */
    public RunView rateRun(AuthUser u, long runId, Integer rating, String comment) {
        ExperimentRepository.RunRow r = repo.run(runId).orElseThrow(() -> ApiException.notFound("Run"));
        ExperimentRepository.ExperimentRow e = repo.find(r.experimentId()).orElseThrow(() -> ApiException.notFound("Experiment"));
        if (e.userId() != u.id() && !u.isAdmin()) {
            throw ApiException.forbidden("Only the owner of this run can rate it");
        }
        if (!"SUCCEEDED".equals(r.status()) && !"FAILED".equals(r.status()) && !"TIMEOUT".equals(r.status())) {
            throw ApiException.conflict("Wait for the answer to finish before rating it");
        }
        Integer v = rating == null || rating == 0 ? null : rating;
        if (v != null && v != 1 && v != -1) {
            throw ApiException.badRequest("rating must be 1, -1 or 0");
        }
        String cleanComment = comment == null ? null : comment.trim();
        if (cleanComment != null && cleanComment.isEmpty()) cleanComment = null;
        if (cleanComment != null && cleanComment.length() > 500) {
            throw ApiException.badRequest("Feedback comment is limited to 500 characters");
        }
        List<PromptVariable> declared = e.promptVersionId() == null ? List.of() : prompts.version(e.promptVersionId()).variables();
        String questionSnap = AskAnswerSupport.buildQuestionSnapshot(e.title(), e.variableValues(), declared);
        String answerSnap = r.responseText() != null ? r.responseText() : (r.errorMessage() != null ? r.errorMessage() : "");
        Integer finalV = v;
        String finalComment = cleanComment;
        tx.executeWithoutResult(status -> {
            if (finalV == null) {
                jdbc.sql("DELETE FROM compare_feedback WHERE execution_run_id = ? AND user_id = ?")
                        .param(runId).param(u.id()).update();
            } else {
                String storedComment = finalV == -1 ? finalComment : null;
                jdbc.sql("""
                        INSERT INTO compare_feedback (
                            workspace_id, experiment_id, execution_run_id, user_id, model_id,
                            prompt_id, prompt_version_id, system_prompt_snapshot, question_snapshot,
                            answer_snapshot, vote, comment, updated_at
                        ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,now())
                        ON CONFLICT (execution_run_id, user_id) WHERE execution_run_id IS NOT NULL DO UPDATE SET
                            vote = EXCLUDED.vote,
                            comment = EXCLUDED.comment,
                            prompt_id = EXCLUDED.prompt_id,
                            prompt_version_id = EXCLUDED.prompt_version_id,
                            system_prompt_snapshot = EXCLUDED.system_prompt_snapshot,
                            question_snapshot = EXCLUDED.question_snapshot,
                            answer_snapshot = EXCLUDED.answer_snapshot,
                            addressed_by_prompt_id = NULL,
                            addressed_by_prompt_version_id = NULL,
                            addressed_at = NULL,
                            updated_at = now()""")
                        .param(u.workspaceId()).param(e.id()).param(runId).param(u.id()).param(r.modelId())
                        .param(e.promptId()).param(e.promptVersionId())
                        .param(e.systemSnapshot() == null ? "" : e.systemSnapshot())
                        .param(questionSnap).param(answerSnap).param(finalV).param(storedComment)
                        .update();
            }
        });
        return toView(r, u.id());
    }

    public RunView getRun(AuthUser u, long runId) {
        ExperimentRepository.RunRow r = repo.run(runId).orElseThrow(() -> ApiException.notFound("Run"));
        get(u, r.experimentId()); // access check
        return toView(r, u.id());
    }

    RunView toView(ExperimentRepository.RunRow r, long userId) {
        Map<Long, RatingRow> ratings = myRatings(userId, List.of(r.id()));
        return toView(r, usage.forRun(r.id()), ratings.get(r.id()));
    }

    private record RatingRow(int vote, String comment) {}

    private Map<Long, RatingRow> myRatings(long userId, List<Long> runIds) {
        if (runIds == null || runIds.isEmpty()) return Map.of();
        Map<Long, RatingRow> out = new HashMap<>();
        jdbc.sql("SELECT execution_run_id, vote, comment FROM compare_feedback WHERE user_id = :uid AND execution_run_id IN (:rids)")
                .param("uid", userId).param("rids", runIds)
                .query((rs, i) -> Map.entry(rs.getLong("execution_run_id"),
                        new RatingRow(rs.getInt("vote"), rs.getString("comment"))))
                .list()
                .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        return out;
    }

    private RunView toView(ExperimentRepository.RunRow r, Map<String, Object> raw, RatingRow rating) {
        Map<String, Object> usageMap = null, costMap = null;
        if (raw != null) {
            usageMap = new LinkedHashMap<>();
            usageMap.put("inputTokens", raw.get("input_tokens"));
            usageMap.put("outputTokens", raw.get("output_tokens"));
            usageMap.put("totalTokens", raw.get("total_tokens"));
            usageMap.put("cachedInputTokens", raw.get("cached_input_tokens"));
            usageMap.put("reasoningTokens", raw.get("reasoning_tokens"));
            usageMap.put("source", raw.get("usage_source"));
            if (raw.get("total_cost") != null) {
                costMap = new LinkedHashMap<>();
                costMap.put("totalCost", raw.get("total_cost"));
                costMap.put("inputCost", raw.get("input_cost"));
                costMap.put("outputCost", raw.get("output_cost"));
                costMap.put("currency", raw.get("currency"));
                costMap.put("basis", raw.get("cost_basis"));
                costMap.put("pricingVersion", raw.get("pricing_version"));
                costMap.put("inputRatePerToken", raw.get("input_rate_per_token"));
                costMap.put("outputRatePerToken", raw.get("output_rate_per_token"));
                costMap.put("longContextApplied", raw.get("long_context_applied"));
            }
        }
        Double confidence = "SUCCEEDED".equals(r.status()) ? AskAnswerSupport.extractConfidence(r.responseText()) : null;
        return new RunView(r.id(), r.modelId(), r.providerCode(), r.modelIdentifier(), r.modelDisplayName(), r.attempt(),
                r.retryOfRunId(), r.superseded(), r.status(), r.demo(), r.responseText(), r.errorType(), r.errorMessage(),
                r.latencyMs(), r.structuredOutputMode(), r.jsonParseStatus(), r.jsonParseError(), r.jsonExtractedFromFence(),
                r.schemaValidationStatus(), r.schemaErrors(), r.providerMetadata(), usageMap, costMap, r.startedAt(), r.completedAt(),
                confidence, rating == null ? null : rating.vote(), rating == null ? null : rating.comment());
    }

    public record HistoryItem(long id, String title, String userName, Long promptId, String promptName, Integer promptVersionNumber,
                              String executionMode, String outputFormat, Object createdAt, long runCount, long succeeded,
                              long failed, long pending, long totalTokens, java.math.BigDecimal totalCost, List<String> models) {}

    static final List<String> RUN_STATUSES = List.of("PENDING", "RUNNING", "SUCCEEDED", "FAILED", "TIMEOUT");

    public PageResponse<HistoryItem> history(AuthUser u, Long promptId, Long modelId, String status, String q, LocalDate from,
                                             LocalDate to, boolean mineOnly, Integer page, Integer size) {
        return history(u, promptId, modelId, status, q, from, to, mineOnly, false, page, size);
    }

    /** @param includeEvals also list the experiments that LLM eval runs created (left out by default) */
    public PageResponse<HistoryItem> history(AuthUser u, Long promptId, Long modelId, String status, String q, LocalDate from,
                                             LocalDate to, boolean mineOnly, boolean includeEvals, Integer page, Integer size) {
        int p = PageResponse.clampPage(page), s = PageResponse.clampSize(size);
        StringBuilder where = new StringBuilder(" WHERE u.workspace_id = :ws ");
        if (!includeEvals) where.append(" AND e.source = 'PLAYGROUND' ");
        Map<String, Object> params = new HashMap<>();
        params.put("ws", u.workspaceId());
        if (mineOnly || !canViewAll(u)) { where.append(" AND e.user_id = :uid "); params.put("uid", u.id()); }
        if (promptId != null) { where.append(" AND e.prompt_id = :pid "); params.put("pid", promptId); }
        if (modelId != null) { where.append(" AND EXISTS (SELECT 1 FROM execution_runs r WHERE r.experiment_id = e.id AND r.model_id = :mid) "); params.put("mid", modelId); }
        if (status != null && !status.isBlank()) {
            if (!RUN_STATUSES.contains(status.trim().toUpperCase())) {
                throw ApiException.badRequest("Unknown status '" + status + "'. Use one of " + RUN_STATUSES);
            }
            status = status.trim();
            where.append(" AND EXISTS (SELECT 1 FROM execution_runs r WHERE r.experiment_id = e.id AND NOT r.superseded AND r.status = :st) ");
            params.put("st", status.toUpperCase());
        }
        if (q != null && !q.isBlank()) { where.append(" AND e.title ILIKE :q "); params.put("q", "%" + q.trim() + "%"); }
        if (from != null) { where.append(" AND e.created_at >= :from "); params.put("from", from.atStartOfDay().atOffset(ZoneOffset.UTC)); }
        if (to != null) { where.append(" AND e.created_at < :to "); params.put("to", to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC)); }
        String base = " FROM experiments e JOIN users u ON u.id = e.user_id LEFT JOIN prompts p ON p.id = e.prompt_id "
                + "LEFT JOIN prompt_versions pv ON pv.id = e.prompt_version_id " + where;
        long total = jdbc.sql("SELECT count(*)" + base).params(params).query(Long.class).single();
        List<HistoryItem> items = jdbc.sql("""
                SELECT e.id, e.title, u.display_name, e.prompt_id, p.name, pv.version_number, e.execution_mode, e.output_format, e.created_at,
                  (SELECT count(*) FROM execution_runs r WHERE r.experiment_id = e.id AND NOT r.superseded) AS run_count,
                  (SELECT count(*) FROM execution_runs r WHERE r.experiment_id = e.id AND NOT r.superseded AND r.status = 'SUCCEEDED') AS ok,
                  (SELECT count(*) FROM execution_runs r WHERE r.experiment_id = e.id AND NOT r.superseded AND r.status IN ('FAILED','TIMEOUT')) AS bad,
                  (SELECT count(*) FROM execution_runs r WHERE r.experiment_id = e.id AND NOT r.superseded AND r.status IN ('PENDING','RUNNING')) AS pend,
                  (SELECT COALESCE(sum(ur.total_tokens),0) FROM usage_records ur JOIN execution_runs r ON r.id = ur.execution_run_id WHERE r.experiment_id = e.id) AS tokens,
                  (SELECT COALESCE(sum(cr.total_cost),0) FROM cost_records cr JOIN usage_records ur ON ur.id = cr.usage_record_id
                     JOIN execution_runs r ON r.id = ur.execution_run_id WHERE r.experiment_id = e.id) AS cost,
                  (SELECT string_agg(DISTINCT r.model_identifier, ',') FROM execution_runs r WHERE r.experiment_id = e.id) AS models
                """ + base + " ORDER BY e.created_at DESC, e.id DESC LIMIT :lim OFFSET :off")
                .params(params).param("lim", s).param("off", p * s)
                .query((rs, i) -> new HistoryItem(rs.getLong(1), rs.getString(2), rs.getString(3), (Long) rs.getObject(4), rs.getString(5),
                        (Integer) rs.getObject(6), rs.getString(7), rs.getString(8), rs.getObject(9, java.time.OffsetDateTime.class),
                        rs.getLong(10), rs.getLong(11), rs.getLong(12), rs.getLong(13), rs.getLong(14), rs.getBigDecimal(15),
                        rs.getString(16) == null ? List.of() : List.of(rs.getString(16).split(","))))
                .list();
        return PageResponse.of(items, p, s, total);
    }
}
