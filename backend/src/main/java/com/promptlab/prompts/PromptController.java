package com.promptlab.prompts;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.auth.CurrentUser;
import com.promptlab.common.PageResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/prompts")
@Tag(name = "Prompt library")
public class PromptController {
    private final PromptService service;

    public PromptController(PromptService service) { this.service = service; }

    public record PromptRequest(@Size(max = 160) String name, String description, @Size(max = 80) String category,
                                String systemInstructions, String userTemplate, @Valid List<PromptVariable> variables,
                                String outputFormat, JsonNode outputSchema, @Size(max = 400) String changeNote,
                                Boolean forceDraft, List<Long> addressedFeedbackIds,
                                List<String> memoryTypes, Boolean memoryWrite, @Size(max = 40) String icon) {
        PromptService.Content content() {
            if (userTemplate == null && systemInstructions == null && variables == null && outputFormat == null && outputSchema == null)
                return null;
            return new PromptService.Content(systemInstructions, userTemplate, variables, outputFormat, outputSchema);
        }
    }
    public record StatusRequest(@NotNull PromptService.Status status) {}
    public record ResolveRequest(Integer versionNumber, Map<String, String> values) {}

    @GetMapping
    public PageResponse<?> list(@RequestParam(required = false) String q,
                                @RequestParam(required = false) PromptService.Status status,
                                @RequestParam(required = false) String category,
                                @RequestParam(required = false) Integer page,
                                @RequestParam(required = false) Integer size) {
        var u = CurrentUser.get();
        if (u.isConsumerOnly()) {
            return service.listConsumer(u, q, status, category, page, size);
        }
        return service.list(u, q, status, category, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PromptService.Prompt create(@Valid @RequestBody PromptRequest r) {
        if (r.name() == null || r.name().isBlank()) throw com.promptlab.common.ApiException.badRequest("name is required");
        return service.create(CurrentUser.get(), r.name(), r.description(), r.category(), r.content(), r.changeNote(),
                r.addressedFeedbackIds(), r.memoryTypes(), r.memoryWrite(), r.icon());
    }

    @GetMapping("/{id}")
    public Object get(@PathVariable long id) {
        var u = CurrentUser.get();
        return u.isConsumerOnly() ? service.getConsumer(u, id) : service.get(u, id);
    }

    @PutMapping("/{id}")
    public PromptService.Prompt update(@PathVariable long id, @Valid @RequestBody PromptRequest r) {
        return service.update(CurrentUser.get(), id, r.name(), r.description(), r.category(), r.content(), r.changeNote(),
                Boolean.TRUE.equals(r.forceDraft()), r.addressedFeedbackIds(), r.memoryTypes(), r.memoryWrite(), r.icon());
    }

    @GetMapping("/{id}/versions")
    public List<PromptService.Version> versions(@PathVariable long id) { return service.versions(CurrentUser.get(), id); }

    @GetMapping("/{id}/versions/{number}")
    public PromptService.Version version(@PathVariable long id, @PathVariable int number) {
        var u = CurrentUser.get();
        if (u.isConsumerOnly()) {
            throw com.promptlab.common.ApiException.forbidden("Consumers cannot view prompt internals or version history");
        }
        return service.versionOf(u, id, number);
    }

    public record RestoreRequest(@Size(max = 300) String changeNote) {}

    @PostMapping("/{id}/versions/{number}/restore")
    @io.swagger.v3.oas.annotations.Operation(summary = "Roll back: save an older version's content as a new current version")
    public PromptService.Prompt restore(@PathVariable long id, @PathVariable int number,
                                        @Valid @RequestBody(required = false) RestoreRequest r) {
        return service.restoreVersion(CurrentUser.get(), id, number, r == null ? null : r.changeNote());
    }

    @PutMapping("/{id}/status")
    public PromptService.Prompt status(@PathVariable long id, @Valid @RequestBody StatusRequest r) {
        return service.setStatus(CurrentUser.get(), id, r.status());
    }

    /** Renders the prompt with the given values and reports missing required variables (400 MISSING_VARIABLES). */
    @PostMapping("/{id}/resolve")
    public PromptService.ResolvedPrompt resolve(@PathVariable long id, @RequestBody ResolveRequest r) {
        var u = CurrentUser.get();
        if (u.isConsumerOnly()) {
            throw com.promptlab.common.ApiException.forbidden("Consumers cannot resolve prompt templates directly");
        }
        PromptService.Prompt p = service.get(u, id);
        PromptService.Version v = r.versionNumber() == null ? p.currentVersion() : service.versionOf(u, id, r.versionNumber());
        return service.resolve(u, v.systemInstructions(), v.userTemplate(), v.variables(), r.values());
    }
}
