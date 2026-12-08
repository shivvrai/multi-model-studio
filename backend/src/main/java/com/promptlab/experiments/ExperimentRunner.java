package com.promptlab.experiments;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.common.ApiException;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.providers.*;
import com.promptlab.usage.UsageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Executes one execution_run row end to end. Each run is independent: one failure never touches another run. */
@Component
public class ExperimentRunner {
    private static final Logger log = LoggerFactory.getLogger(ExperimentRunner.class);

    private final ExperimentRepository repo;
    private final ProviderGateway gateway;
    private final ModelRegistryService models;
    private final JsonValidationService json;
    private final UsageService usage;
    private final SettingsService settings;

    public ExperimentRunner(ExperimentRepository repo, ProviderGateway gateway, ModelRegistryService models,
                            JsonValidationService json, UsageService usage, SettingsService settings) {
        this.repo = repo;
        this.gateway = gateway;
        this.models = models;
        this.json = json;
        this.usage = usage;
        this.settings = settings;
    }

    /**
     * Never throws and never leaves the run PENDING or RUNNING: anything unexpected (a database hiccup, a bad setting)
     * ends the run as FAILED / INTERNAL_ERROR, so the experiment completes and the UI stops polling.
     */
    public void execute(long runId, long workspaceId) {
        executeInternal(runId, workspaceId, null, null);
    }

    public void executeStreaming(long runId, long workspaceId, ModelAdapter.StreamListener listener, StreamCancellation cancel) {
        executeInternal(runId, workspaceId, listener, cancel);
    }

    private void executeInternal(long runId, long workspaceId, ModelAdapter.StreamListener listener, StreamCancellation cancel) {
        try {
            executeRun(runId, workspaceId, listener, cancel);
        } catch (RuntimeException e) {
            log.error("Run {} failed before it could finish: {}", runId, e.toString());
            try {
                repo.markFailedIfUnfinished(runId, "INTERNAL_ERROR", "Unexpected error while executing the run");
            } catch (RuntimeException again) {
                log.error("Run {} could not be marked as failed: {}", runId, again.toString());
            }
        }
    }

    private void executeRun(long runId, long workspaceId, ModelAdapter.StreamListener listener, StreamCancellation cancel) {
        ExperimentRepository.RunRow run = repo.run(runId).orElseThrow();
        ExperimentRepository.ExperimentRow exp = repo.find(run.experimentId()).orElseThrow();
        ModelInfo model;
        try {
            model = models.requireUsable(run.modelId());
        } catch (ApiException e) {
            repo.markFailed(runId, "FAILED", "MODEL_UNAVAILABLE", e.getMessage(), 0, Map.of());
            log.info("Run {} skipped because model {} is not usable: {}", runId, run.modelId(), e.getMessage());
            return;
        }
        int timeoutSec = settings.getInt(workspaceId, "execution.timeout_seconds", 60);
        int workspaceMax = settings.getInt(workspaceId, "execution.max_output_tokens", 4096);
        ResponseDetail detail = ResponseDetail.parse(exp.responseDetail());
        String effectiveSystem = ResponseDetail.effectiveSystem(exp.systemSnapshot(), detail, exp.outputFormat());
        boolean thinking = ResponseDetail.isThinkingModel(model, repo.hasReasoningHistory(workspaceId, model.id()));
        int maxOut = ResponseDetail.computeMaxOutputTokens(detail, exp.outputFormat(), model.maxOutputTokens(),
                workspaceMax, thinking, ResponseDetail.REASONING_ALLOWANCE_TOKENS);
        List<ChatMessage> msgs = List.of(ChatMessage.user(exp.resolvedPrompt()));
        JsonNode activeSchema = "JSON".equalsIgnoreCase(exp.outputFormat()) ? exp.outputSchema() : null;
        int approxInputTokens = TokenUsage.estimateRequestTokens(model, effectiveSystem, msgs, exp.outputFormat(), activeSchema);
        String ctxError = TokenUsage.contextWindowError(model, approxInputTokens, maxOut);
        if (ctxError != null) {
            repo.markFailed(runId, "FAILED", "CONTEXT_WINDOW_EXCEEDED", ctxError, 0, Map.of());
            log.info("Run {} ({}/{}) failed pre-flight: {} + {} tokens > context window {}",
                    runId, model.providerCode(), model.modelIdentifier(), approxInputTokens, maxOut, model.contextWindowTokens());
            return;
        }
        if (cancel != null && cancel.isCancelled()) {
            repo.markFailed(runId, "FAILED", "CANCELLED", "Run was cancelled", 0, Map.of());
            return;
        }
        repo.markRunning(runId);
        ProviderRequest req = new ProviderRequest(model.providerCode(), model.modelIdentifier(), effectiveSystem,
                msgs, exp.outputFormat(), activeSchema, maxOut,
                model.supportsNativeJsonSchema(), model.supportsJsonMode(), run.attempt(),
                // playground runs compare models on the same footing: low effort keeps them fast and cheap
                model.supportsEffort() ? "low" : null);
        long start = System.nanoTime();
        try {
            ProviderResult res = listener != null
                    ? gateway.callStreaming(req, run.demo(), Duration.ofSeconds(timeoutSec), listener, cancel)
                    : gateway.call(req, run.demo(), Duration.ofSeconds(timeoutSec));
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            try {
                usage.record(exp.userId(), run.modelId(), exp.promptId(), runId, null, res.usage());
            } catch (RuntimeException e) {
                // the provider already answered (and may have billed): keep the response even if its usage row fails
                log.error("Run {}: usage could not be recorded: {}", runId, e.toString());
            }
            String text = res.text() == null ? "" : res.text();
            if ("TEXT".equals(exp.outputFormat()) && text.isBlank()) {
                boolean truncated = Boolean.TRUE.equals(res.metadata() == null ? null : res.metadata().get("truncated"));
                String msg = truncated
                        ? "The model used its whole output budget (" + maxOut + " tokens) before writing an answer. Raise \"Max output tokens\" in Settings."
                        : "The model returned no text.";
                repo.markFailed(runId, "FAILED", "EMPTY_REPLY", msg, latency, res.metadata() == null ? Map.of() : res.metadata());
                return;
            }
            String parse = "NOT_APPLICABLE", parseErr = null, schemaStatus = "NOT_APPLICABLE";
            boolean fenced = false;
            List<String> schemaErrors = List.of();
            if ("JSON".equals(exp.outputFormat())) {
                JsonValidationService.Result v = json.validate(res.text(), exp.outputSchema());
                parse = v.parseStatus().name();
                parseErr = v.parseError();
                fenced = v.extractedFromCodeFence();
                schemaStatus = v.schemaStatus().name();
                schemaErrors = v.schemaErrors();
            }
            repo.markSucceeded(runId, res.text(), latency, res.structuredOutputMode(), parse, parseErr, fenced, schemaStatus,
                    schemaErrors, res.metadata());
        } catch (ProviderException e) {
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            String status = e.type() == ProviderException.Type.TIMEOUT ? "TIMEOUT" : "FAILED";
            Map<String, Object> meta = new LinkedHashMap<>();
            if (e.httpStatus() != null) meta.put("httpStatus", e.httpStatus());
            repo.markFailed(runId, status, e.type().name(), e.getMessage(), latency, meta);
            log.info("Run {} ({}/{}) {}: {} - {}", runId, model.providerCode(), model.modelIdentifier(), status, e.type(), e.getMessage());
        } catch (RuntimeException e) {
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            repo.markFailed(runId, "FAILED", "INTERNAL_ERROR", "Unexpected error while executing the run", latency, Map.of());
            log.error("Run {} failed unexpectedly: {}", runId, e.toString());
        }
    }
}
