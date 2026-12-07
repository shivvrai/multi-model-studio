package com.promptlab.admin;

import com.promptlab.auth.AuthUser;
import com.promptlab.auth.CurrentUser;
import com.promptlab.config.AppProperties;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
@Tag(name = "Settings")
public class SettingsController {
    private final SettingsService settings;
    private final AppProperties props;

    public SettingsController(SettingsService settings, AppProperties props) {
        this.settings = settings;
        this.props = props;
    }

    /** Readable by every user for execution mode and key status; internal settings are admin-only. */
    @GetMapping
    public Map<String, Object> get() {
        AuthUser u = CurrentUser.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settings", u.isAdmin() ? settings.all(u.workspaceId()) : Map.of());
        out.put("executionMode", settings.executionMode(u.workspaceId()));
        out.put("configuredMode", settings.configuredMode(u.workspaceId()));
        out.put("providerCredentials", Map.of("openai", props.hasOpenAiKey(), "anthropic", props.hasAnthropicKey()));
        out.put("authentication", "LOCAL_DEMO_HTTP_BASIC");
        return out;
    }

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> update(@RequestBody Map<String, String> changes) {
        AuthUser u = CurrentUser.get();
        changes.forEach((k, v) -> settings.put(u.workspaceId(), k, v));
        return get();
    }
}
