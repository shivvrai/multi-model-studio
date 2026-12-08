package com.promptlab.budgets;

import com.promptlab.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/budgets")
@Tag(name = "Budgets: monthly spend limits per user or model")
public class BudgetController {
    private final BudgetService service;

    public BudgetController(BudgetService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    @Operation(summary = "Budgets with this month's spend and state (OK, WARNING, EXCEEDED)")
    public BudgetService.Overview list() { return service.overview(CurrentUser.get()); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public BudgetService.Budget create(@RequestBody BudgetService.Upsert r) { return service.create(CurrentUser.get(), r); }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public BudgetService.Budget update(@PathVariable long id, @RequestBody BudgetService.Upsert r) {
        return service.update(CurrentUser.get(), id, r);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void delete(@PathVariable long id) { service.delete(CurrentUser.get(), id); }
}
