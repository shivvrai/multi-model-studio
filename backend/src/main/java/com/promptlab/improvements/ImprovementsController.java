package com.promptlab.improvements;

import com.promptlab.auth.AuthUser;
import com.promptlab.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/improvements")
@PreAuthorize("hasAnyRole('ADMIN','PROMPT_CREATOR')")
@Tag(name = "Improvements: review Compare Chat feedback and draft prompt revisions")
public class ImprovementsController {
    private final ImprovementsService svc;

    public ImprovementsController(ImprovementsService svc) {
        this.svc = svc;
    }

    public record SuggestFixRequest(Long promptId, String currentSystemInstructions, String currentUserTemplate,
                                    @NotNull Long modelId, List<Long> feedbackIds) {}

    @GetMapping
    @Operation(summary = "List Compare Chat feedback grouped by prompt and model, newest first")
    public ImprovementsService.ImprovementsResponse list(
            @RequestParam(required = false) Long promptId,
            @RequestParam(required = false) String promptFilter,
            @RequestParam(required = false) Long modelId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean onlyUnaddressed) {
        return svc.list(CurrentUser.get(), promptId, promptFilter, modelId, from, to, onlyUnaddressed);
    }

    @GetMapping("/feedback")
    @Operation(summary = "Fetch specific feedback items for the Prompt Editor side panel")
    public List<ImprovementsService.FeedbackItem> feedbackBatch(
            @RequestParam(required = false) List<Long> ids,
            @RequestParam(required = false) Long promptId) {
        return svc.feedbackItems(CurrentUser.get(), ids, promptId);
    }

    @PostMapping("/suggest-fix")
    @Operation(summary = "Ask a chosen model to propose a revised prompt from feedback without auto-saving")
    public ImprovementsService.SuggestFixResponse suggestFix(@Valid @RequestBody SuggestFixRequest r) {
        return svc.suggestFix(CurrentUser.get(), r.promptId(), r.currentSystemInstructions(),
                r.currentUserTemplate(), r.modelId(), r.feedbackIds());
    }
}
