package com.promptlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Integration-test base: real PostgreSQL (promptlab_test), real Flyway migrations, MockMvc with HTTP Basic. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class TestSupport {
    public static final String PW = "demo1234";

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper mapper;
    @Autowired protected JdbcClient jdbc;

    @BeforeEach
    void resetMutableData() {
        jdbc.sql("""
                TRUNCATE memory_skip_stats, user_memories, finance_facts, ask_messages, ask_conversations, finance_consents,
                         compare_feedback, arena_replies, arena_turns, arena_sessions, eval_results, eval_runs, eval_cases, eval_suites,
                         cost_records, usage_records, execution_runs, experiments, memories, conversation_messages,
                         conversation_threads RESTART IDENTITY CASCADE""").update();
        jdbc.sql("UPDATE users SET memory_enabled = TRUE").update();
        jdbc.sql("TRUNCATE budgets RESTART IDENTITY").update();
        jdbc.sql("UPDATE prompts SET current_version_id = NULL").update();
        jdbc.sql("TRUNCATE prompt_versions, prompts RESTART IDENTITY CASCADE").update();
        jdbc.sql("DELETE FROM user_roles WHERE user_id IN (SELECT id FROM users WHERE username LIKE 'tmp%')").update();
        jdbc.sql("DELETE FROM project_members WHERE user_id IN (SELECT id FROM users WHERE username LIKE 'tmp%')").update();
        jdbc.sql("DELETE FROM users WHERE username LIKE 'tmp%'").update();
        // The app ships with no models (they come from the API keys), so the suite registers its own fixture models.
        // Models added by a test are removed again so the suite can be re-run against the same database.
        jdbc.sql("""
                DELETE FROM model_pricing WHERE model_id IN (SELECT id FROM models WHERE model_identifier NOT IN
                  ('gpt-6-luna','gpt-5-nano','claude-haiku-5-5','claude-sonnet-5-5'))""").update();
        jdbc.sql("DELETE FROM models WHERE model_identifier NOT IN ('gpt-6-luna','gpt-5-nano','claude-haiku-5-5','claude-sonnet-5-5')").update();
        jdbc.sql("""
                INSERT INTO models (provider_code, model_identifier, display_name, supports_native_json_schema, supports_json_mode,
                                    context_window_tokens, max_output_tokens, source, notes) VALUES
                  ('openai',    'gpt-6-luna',        'GPT-6 Luna',        TRUE, TRUE,  272000,  16384, 'MANUAL', 'test fixture'),
                  ('openai',    'gpt-5-nano',        'GPT-5 nano',        TRUE, TRUE,  272000,  16384, 'MANUAL', 'test fixture'),
                  ('anthropic', 'claude-haiku-5-5',  'Claude Haiku 5.5',  TRUE, FALSE, 1000000, 16384, 'MANUAL', 'test fixture'),
                  ('anthropic', 'claude-sonnet-5-5', 'Claude Sonnet 5.5', TRUE, FALSE, 1000000, 16384, 'MANUAL', 'test fixture')
                ON CONFLICT (provider_code, model_identifier) DO NOTHING""").update();
        jdbc.sql("""
                INSERT INTO model_pricing (model_id, version, input_price_per_mtok, output_price_per_mtok, cached_input_price_per_mtok,
                                           long_context_threshold_tokens, long_input_price_per_mtok, long_output_price_per_mtok)
                SELECT m.id, 1, p.inp, p.outp, p.cached, p.thr, p.linp, p.loutp
                FROM models m JOIN (VALUES
                  ('gpt-6-luna',        0.10::numeric, 0.50::numeric, 0.01::numeric, NULL::int, NULL::numeric, NULL::numeric),
                  ('gpt-5-nano',        0.05,          0.40,          0.005,         NULL,      NULL,          NULL),
                  ('claude-haiku-5-5',  0.10,          0.50,          0.01,          100000,    0.50,          2.50),
                  ('claude-sonnet-5-5', 2.00,          10.00,         0.10,          NULL,      NULL,          NULL)
                ) AS p(mid, inp, outp, cached, thr, linp, loutp) ON p.mid = m.model_identifier
                WHERE NOT EXISTS (SELECT 1 FROM model_pricing x WHERE x.model_id = m.id AND x.version = 1)""").update();
        jdbc.sql("UPDATE models SET enabled = TRUE, available = TRUE, supports_effort = FALSE").update();
        jdbc.sql("UPDATE providers SET enabled = TRUE").update();
        jdbc.sql("DELETE FROM model_pricing WHERE version > 1").update();
        jdbc.sql("UPDATE model_pricing SET active = TRUE").update();
        jdbc.sql("DELETE FROM workspace_settings WHERE setting_key IN ('execution.mode')").update();
        jdbc.sql("UPDATE workspace_settings SET setting_value = '16000' WHERE setting_key = 'context.char_budget'").update();
        jdbc.sql("UPDATE workspace_settings SET setting_value = '8' WHERE setting_key = 'context.recent_messages'").update();
        jdbc.sql("UPDATE workspace_settings SET setting_value = '60' WHERE setting_key = 'execution.timeout_seconds'").update();
        // demo users are members of the demo project; keep that invariant
        jdbc.sql("""
                INSERT INTO project_members (project_id, user_id)
                SELECT p.id, u.id FROM projects p, users u WHERE p.name = 'Payroll Extraction'
                  AND u.username IN ('admin','creator','writer','consumer','analyst') ON CONFLICT DO NOTHING""").update();
        jdbc.sql("DELETE FROM project_members WHERE project_id NOT IN (SELECT id FROM projects WHERE name = 'Payroll Extraction')").update();
    }

    protected long modelId(String identifier) {
        return jdbc.sql("SELECT id FROM models WHERE model_identifier = ?").param(identifier).query(Long.class).single();
    }

    protected long projectId() {
        return jdbc.sql("SELECT id FROM projects WHERE name = 'Payroll Extraction'").query(Long.class).single();
    }

    protected void setMode(String mode) {
        jdbc.sql("""
                INSERT INTO workspace_settings (workspace_id, setting_key, setting_value) SELECT id, 'execution.mode', ? FROM workspaces
                ON CONFLICT (workspace_id, setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value""").param(mode).update();
    }

    protected void setSetting(String key, String value) {
        jdbc.sql("UPDATE workspace_settings SET setting_value = ? WHERE setting_key = ?").param(value).param(key).update();
    }

    // ---- HTTP helpers
    protected MvcResult call(String user, MockHttpServletRequestBuilder req, Object body, int expectedStatus) throws Exception {
        req = req.with(httpBasic(user, PW)).contentType(MediaType.APPLICATION_JSON);
        if (body != null) req = req.content(body instanceof String s ? s : mapper.writeValueAsString(body));
        MvcResult r = mvc.perform(req).andReturn();
        int status = r.getResponse().getStatus();
        if (status != expectedStatus) {
            throw new AssertionError("Expected HTTP " + expectedStatus + " but got " + status + ": " + r.getResponse().getContentAsString());
        }
        return r;
    }

    protected JsonNode json(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return s.isEmpty() ? null : mapper.readTree(s);
    }

    protected JsonNode doGet(String user, String url, int status) throws Exception { return json(call(user, get(url), null, status)); }
    protected JsonNode doPost(String user, String url, Object body, int status) throws Exception { return json(call(user, post(url), body, status)); }
    protected JsonNode doPut(String user, String url, Object body, int status) throws Exception { return json(call(user, put(url), body, status)); }
    protected JsonNode doPatch(String user, String url, Object body, int status) throws Exception { return json(call(user, patch(url), body, status)); }
    protected JsonNode doDelete(String user, String url, int status) throws Exception { return json(call(user, delete(url), null, status)); }

    protected static final String SCHEMA = """
            {"type":"object","required":["employee_name","gross_salary"],
             "properties":{"employee_name":{"type":"string"},"gross_salary":{"type":"number","minimum":0}},
             "additionalProperties":false}""";
}
