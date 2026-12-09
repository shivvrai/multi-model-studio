package com.promptlab.admin;

import com.promptlab.common.ApiException;
import com.promptlab.config.AppProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
public class SettingsService {
    public static final String MODE = "execution.mode";
    private static final Set<String> EDITABLE = Set.of(
            "context.char_budget", "context.recent_messages", "context.relevant_messages", "context.max_memories",
            "execution.timeout_seconds", "execution.max_output_tokens", "chat.system_instructions",
            "ask.judge_model_id", MODE);

    private final JdbcClient jdbc;
    private final AppProperties props;

    public SettingsService(JdbcClient jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public Map<String, String> all(long workspaceId) {
        Map<String, String> m = new LinkedHashMap<>();
        jdbc.sql("SELECT setting_key, setting_value FROM workspace_settings WHERE workspace_id = ? ORDER BY setting_key")
                .param(workspaceId).query(rs -> { m.put(rs.getString(1), rs.getString(2)); });
        m.putIfAbsent(MODE, normalizeMode(props.mode()));
        return m;
    }

    public String get(long workspaceId, String key, String fallback) {
        return jdbc.sql("SELECT setting_value FROM workspace_settings WHERE workspace_id = ? AND setting_key = ?")
                .param(workspaceId).param(key).query(String.class).optional().orElse(fallback);
    }

    public int getInt(long workspaceId, String key, int fallback) {
        try {
            return Integer.parseInt(get(workspaceId, key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * The mode calls actually run in: DEMO or LIVE. The workspace setting (set by an admin) wins over the PROMPTLAB_MODE
     * default; AUTO means LIVE as soon as any provider key is configured and DEMO when none is.
     */
    public String executionMode(long workspaceId) {
        String m = configuredMode(workspaceId);
        return m.equals("AUTO") ? (props.hasAnyKey() ? "LIVE" : "DEMO") : m;
    }

    /** AUTO, LIVE or DEMO, as configured (before AUTO is resolved). */
    public String configuredMode(long workspaceId) {
        return normalizeMode(get(workspaceId, MODE, props.mode()));
    }

    public void put(long workspaceId, String key, String value) {
        if (!EDITABLE.contains(key)) throw ApiException.badRequest("Unknown or read-only setting: " + key);
        if (value == null || value.isBlank()) throw ApiException.badRequest("Setting value must not be blank");
        if (key.equals(MODE)) value = normalizeMode(value);
        if (key.equals("ask.judge_model_id")) {
            String trimmed = value.trim();
            if (!"auto".equalsIgnoreCase(trimmed)) {
                try {
                    long mid = Long.parseLong(trimmed);
                    if (mid <= 0) throw ApiException.badRequest("ask.judge_model_id must be a positive model ID or 'auto'");
                } catch (NumberFormatException e) {
                    throw ApiException.badRequest("ask.judge_model_id must be a numeric model ID or 'auto'");
                }
            } else {
                value = "auto";
            }
        }
        if (!key.equals(MODE) && (key.startsWith("context.") || key.startsWith("execution."))) {
            int v;
            try { v = Integer.parseInt(value.trim()); } catch (NumberFormatException e) {
                throw ApiException.badRequest(key + " must be an integer");
            }
            if (v < 0 || v > 1_000_000) throw ApiException.badRequest(key + " is out of range");
            if (key.equals("context.char_budget") && v < 1000) throw ApiException.badRequest("context.char_budget must be at least 1000");
            if (key.equals("execution.timeout_seconds") && (v < 5 || v > 600)) throw ApiException.badRequest("timeout must be 5-600 seconds");
        }
        jdbc.sql("""
                INSERT INTO workspace_settings (workspace_id, setting_key, setting_value) VALUES (?, ?, ?)
                ON CONFLICT (workspace_id, setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now()
                """).param(workspaceId).param(key).param(value.trim()).update();
    }

    private static String normalizeMode(String mode) {
        String m = mode == null || mode.isBlank() ? "AUTO" : mode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!m.equals("DEMO") && !m.equals("LIVE") && !m.equals("AUTO"))
            throw ApiException.badRequest("execution.mode must be AUTO, LIVE or DEMO");
        return m;
    }
}
