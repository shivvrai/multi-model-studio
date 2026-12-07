package com.promptlab.auth;

import com.promptlab.admin.SettingsService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@Tag(name = "Authentication")
public class AuthController {
    private final SettingsService settings;

    public AuthController(SettingsService settings) { this.settings = settings; }

    @GetMapping("/api/health")
    public Map<String, String> health() { return Map.of("status", "UP"); }

    /** Validates HTTP Basic credentials and returns the current user. Used by the UI as its "login" call. */
    @GetMapping("/api/auth/me")
    public Map<String, Object> me() {
        AuthUser u = CurrentUser.get();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("username", u.username());
        m.put("displayName", u.displayName());
        m.put("workspaceId", u.workspaceId());
        m.put("roles", u.roles());
        m.put("executionMode", settings.executionMode(u.workspaceId()));
        m.put("authentication", "LOCAL_DEMO_HTTP_BASIC");
        return m;
    }
}
