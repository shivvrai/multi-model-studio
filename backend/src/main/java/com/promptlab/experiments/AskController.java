package com.promptlab.experiments;

import com.promptlab.auth.CurrentUser;
import com.promptlab.budgets.BudgetService;
import com.promptlab.prompts.PromptService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/ask")
@Tag(name = "Consumer Ask")
public class AskController {
    private final PromptService prompts;
    private final ExperimentService experiments;
    private final BudgetService budgets;

    public AskController(PromptService prompts, ExperimentService experiments, BudgetService budgets) {
        this.prompts = prompts;
        this.experiments = experiments;
        this.budgets = budgets;
    }

    @GetMapping("/prompts")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "List approved prompts using the consumer-safe DTO (no system instructions or templates)")
    public List<PromptService.ConsumerPrompt> prompts(@RequestParam(required = false) String q,
                                                      @RequestParam(required = false) String category) {
        return prompts.listApprovedForAsk(CurrentUser.get(), q, category);
    }

    @GetMapping("/experiments/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Fetch one Ask run with consumer sanitization and confidence-first card ordering")
    public ExperimentService.ExperimentView experiment(@PathVariable long id) {
        return experiments.getForAsk(CurrentUser.get(), id);
    }

    @GetMapping("/spend")
    @Operation(summary = "Current user's monthly tokens, spend, and personal budget status")
    public BudgetService.PersonalSpend spend() {
        return budgets.personalSpend(CurrentUser.get());
    }
}
