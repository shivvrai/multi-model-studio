package com.promptlab.experiments;

import com.promptlab.auth.CurrentUser;
import com.promptlab.common.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;

@RestController
@RequestMapping("/api")
@Tag(name = "Experiments (multi-model playground) and history")
public class ExperimentController {
    private final ExperimentService service;
    private final CostEstimateService estimates;

    public ExperimentController(ExperimentService service, CostEstimateService estimates) {
        this.service = service;
        this.estimates = estimates;
    }

    @PostMapping("/experiments/estimate")
    @Operation(summary = "Estimate tokens and cost per model before running (same validation as a run; nothing is saved or sent)")
    public CostEstimateService.Estimate estimate(@RequestBody ExperimentService.CreateRequest r) {
        return estimates.estimate(CurrentUser.get(), r);
    }

    @PostMapping("/experiments")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Run one resolved prompt against several models concurrently",
            description = "Returns immediately with PENDING runs; poll GET /api/experiments/{id}. Pass wait=true to block until all runs finish.")
    public ExperimentService.ExperimentView create(@RequestBody ExperimentService.CreateRequest r,
                                                   @RequestParam(defaultValue = "false") boolean wait) {
        return service.create(CurrentUser.get(), r, wait);
    }

    @PostMapping(value = "/experiments/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Run one resolved prompt against all selected models in parallel and stream SSE events per model")
    public SseEmitter stream(@RequestBody ExperimentService.CreateRequest r) {
        return service.streamExperiment(CurrentUser.get(), r);
    }

    @GetMapping("/experiments/{id}")
    public ExperimentService.ExperimentView get(@PathVariable long id) { return service.get(CurrentUser.get(), id); }

    @GetMapping("/experiments")
    public PageResponse<ExperimentService.HistoryItem> history(
            @RequestParam(required = false) Long promptId, @RequestParam(required = false) Long modelId,
            @RequestParam(required = false) String status, @RequestParam(required = false) String q,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "false") boolean includeEvals,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.history(CurrentUser.get(), promptId, modelId, status, q, from, to, mine, includeEvals, page, size);
    }

    @GetMapping("/runs/{runId}")
    public ExperimentService.RunView run(@PathVariable long runId) { return service.getRun(CurrentUser.get(), runId); }

    @PostMapping("/runs/{runId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Retry one FAILED/TIMEOUT run without repeating successful runs")
    public ExperimentService.RunView retry(@PathVariable long runId, @RequestParam(defaultValue = "false") boolean wait) {
        return service.retry(CurrentUser.get(), runId, wait);
    }

    @PostMapping(value = "/runs/{runId}/retry/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Retry one FAILED/TIMEOUT run and stream SSE tokens")
    public SseEmitter retryStream(@PathVariable long runId) {
        return service.retryStream(CurrentUser.get(), runId);
    }

    public record RatingRequest(Integer rating, String comment) {}

    @PutMapping("/runs/{runId}/rating")
    @Operation(summary = "Rate a finished run thumbs up/down with optional comment (flows into Improvements)")
    public ExperimentService.RunView rateRun(@PathVariable long runId, @RequestBody RatingRequest r) {
        return service.rateRun(CurrentUser.get(), runId, r == null ? null : r.rating(), r == null ? null : r.comment());
    }
}
