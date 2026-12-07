package com.promptlab.analytics;

import com.promptlab.auth.AuthUser;
import com.promptlab.auth.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/api")
@Tag(name = "Usage and spend analytics")
public class AnalyticsController {
    private final AnalyticsService service;

    public AnalyticsController(AnalyticsService service) { this.service = service; }

    /** basis: ALL (default), LIVE (exclude demo), PROVIDER_USAGE, ESTIMATED_USAGE or DEMO. */
    @GetMapping("/analytics/usage")
    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    public Map<String, Object> usage(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) String basis) {
        if (from != null && to != null && to.isBefore(from)) throw com.promptlab.common.ApiException.badRequest("'to' must not be before 'from'");
        return service.summary(CurrentUser.get().workspaceId(), new AnalyticsService.Range(from, to, basis));
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        AuthUser u = CurrentUser.get();
        return service.dashboard(u.workspaceId(), u.id());
    }
}
