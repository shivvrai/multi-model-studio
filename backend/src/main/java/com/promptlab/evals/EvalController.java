package com.promptlab.evals;

import com.promptlab.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/evals")
@Tag(name = "LLM evals", description = "Test cases for a prompt, run across models and graded by rules and an optional LLM judge")
public class EvalController {
    private final EvalService service;

    public EvalController(EvalService service) { this.service = service; }

    @GetMapping("/suites")
    @Operation(summary = "List eval suites (optionally for one prompt)")
    public List<EvalService.Suite> suites(@RequestParam(required = false) Long promptId) {
        return service.listSuites(CurrentUser.get(), promptId);
    }

    @PostMapping("/suites")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a suite for a prompt, optionally with its first test cases")
    public EvalService.SuiteDetail create(@RequestBody EvalService.SuiteRequest r) {
        return service.createSuite(CurrentUser.get(), r);
    }

    @GetMapping("/suites/{id}")
    @Operation(summary = "A suite with its test cases and recent runs")
    public EvalService.SuiteDetail get(@PathVariable long id) { return service.getSuite(CurrentUser.get(), id); }

    @PatchMapping("/suites/{id}")
    public EvalService.SuiteDetail update(@PathVariable long id, @RequestBody EvalService.SuiteRequest r) {
        return service.updateSuite(CurrentUser.get(), id, r);
    }

    @DeleteMapping("/suites/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete (archive) a suite; past runs and their usage stay on record")
    public void delete(@PathVariable long id) { service.deleteSuite(CurrentUser.get(), id); }

    @PostMapping("/suites/{id}/cases")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a test case: variable values, an optional expected output and the checks that grade it")
    public EvalService.TestCase addCase(@PathVariable long id, @RequestBody EvalService.CaseRequest r) {
        return service.addCase(CurrentUser.get(), id, r);
    }

    @PutMapping("/cases/{caseId}")
    public EvalService.TestCase updateCase(@PathVariable long caseId, @RequestBody EvalService.CaseRequest r) {
        return service.updateCase(CurrentUser.get(), caseId, r);
    }

    @DeleteMapping("/cases/{caseId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCase(@PathVariable long caseId) { service.deleteCase(CurrentUser.get(), caseId); }

    @GetMapping("/suites/{id}/runs")
    public List<EvalService.RunSummary> runs(@PathVariable long id) { return service.listRuns(CurrentUser.get(), id); }

    @PostMapping("/suites/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Run every test case on every chosen model and grade the outputs",
            description = "Returns at once with status RUNNING; poll GET /api/evals/runs/{runId}. Pass wait=true to block until it finishes.")
    public EvalService.RunDetail run(@PathVariable long id, @RequestBody EvalService.RunRequest r,
                                     @RequestParam(defaultValue = "false") boolean wait) {
        return service.startRun(CurrentUser.get(), id, r, wait);
    }

    @GetMapping("/runs/{runId}")
    @Operation(summary = "Leaderboard per model and the graded case x model grid")
    public EvalService.RunDetail getRun(@PathVariable long runId) { return service.getRun(CurrentUser.get(), runId); }
}
