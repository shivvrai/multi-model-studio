package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Test 9: the five roles are enforced by the backend. */
class RoleAuthorizationIT extends TestSupport {

    @Test
    void unauthenticatedAndBadPasswordsAreRejected() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/prompts"))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(401));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/me")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic("admin", "wrong")))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(401));
        assertThat(doGet("analyst", "/api/auth/me", 200).path("roles").get(0).asText()).isEqualTo("ANALYST");
    }

    @Test
    void promptPermissions() throws Exception {
        doPost("consumer", "/api/prompts", Map.of("name", "c", "userTemplate", "x"), 403);
        doPost("writer", "/api/prompts", Map.of("name", "w", "userTemplate", "x"), 403);
        doPost("analyst", "/api/prompts", Map.of("name", "a", "userTemplate", "x"), 403);
        long id = doPost("creator", "/api/prompts", Map.of("name", "Owned", "userTemplate", "Hi {{x}}"), 201).path("id").asLong();

        // writers edit existing prompts (each edit is a new version); consumers and analysts cannot
        assertThat(doPut("writer", "/api/prompts/" + id, Map.of("userTemplate", "edited {{x}}"), 200)
                .path("currentVersion").path("versionNumber").asInt()).isEqualTo(2);
        doPut("analyst", "/api/prompts/" + id, Map.of("userTemplate", "analyst edit {{x}}"), 403);
        // another creator cannot edit a prompt they don't own
        long otherCreator = doPost("admin", "/api/users", Map.of("username", "tmpcreator", "displayName", "Tmp Creator",
                "password", PW, "roles", List.of("PROMPT_CREATOR")), 201).path("id").asLong();
        assertThat(otherCreator).isPositive();
        doPut("tmpcreator", "/api/prompts/" + id, Map.of("userTemplate", "not mine {{x}}"), 403);
        // writer cannot approve
        doPut("writer", "/api/prompts/" + id + "/status", Map.of("status", "APPROVED"), 403);

        // consumer: cannot see or run drafts, cannot run ad-hoc prompts, can run approved prompts
        doGet("consumer", "/api/prompts/" + id, 404);
        Map<String, Object> run = Map.of("promptId", id, "values", Map.of("x", "1"), "modelIds", List.of(modelId("gpt-6-luna")));
        doPost("consumer", "/api/experiments", run, 404);
        doPost("consumer", "/api/experiments", Map.of("userTemplate", "free text", "modelIds", List.of(modelId("gpt-6-luna"))), 403);
        doPut("creator", "/api/prompts/" + id + "/status", Map.of("status", "APPROVED"), 200);
        assertThat(doGet("consumer", "/api/prompts", 200).path("total").asInt()).isEqualTo(1);
        doPost("consumer", "/api/experiments?wait=true", run, 202);
        // a writer's edit to an approved prompt needs re-approval before consumers can run it
        assertThat(doPut("writer", "/api/prompts/" + id, Map.of("userTemplate", "unreviewed {{x}}"), 200)
                .path("status").asText()).isEqualTo("DRAFT");
        doPost("consumer", "/api/experiments", run, 404);
        doPut("creator", "/api/prompts/" + id + "/status", Map.of("status", "APPROVED"), 200);
        // the owner editing their own approved prompt keeps it approved
        assertThat(doPut("creator", "/api/prompts/" + id, Map.of("userTemplate", "owner edit {{x}}"), 200)
                .path("status").asText()).isEqualTo("APPROVED");
        doPost("consumer", "/api/experiments?wait=true", run, 202);
        // consumers run only the current approved version, never an older one
        Map<String, Object> oldVersion = new HashMap<>(run);
        oldVersion.put("versionNumber", 1);
        doPost("consumer", "/api/experiments", oldVersion, 403);
        doPost("creator", "/api/experiments?wait=true", oldVersion, 202);
        // archived prompts cannot be run by anyone
        doPut("admin", "/api/prompts/" + id + "/status", Map.of("status", "ARCHIVED"), 200);
        doPost("creator", "/api/experiments", run, 403);
        doPut("writer", "/api/prompts/" + id, Map.of("userTemplate", "after archive {{x}}"), 403);
    }

    @Test
    void analyticsAndAdminEndpoints() throws Exception {
        doGet("analyst", "/api/analytics/usage", 200);
        doGet("admin", "/api/analytics/usage", 200);
        for (String u : List.of("consumer", "creator", "writer")) {
            JsonNode err = doGet(u, "/api/analytics/usage", 403);
            assertThat(err.path("message").asText()).contains("Analyst").contains("Ask an admin");
        }

        assertThat(doGet("analyst", "/api/users", 403).path("message").asText()).contains("Admin").contains("Ask an admin");
        doPost("creator", "/api/users", Map.of("username", "tmpx", "displayName", "x", "password", "longenough", "roles", List.of("ADMIN")), 403);
        doPost("admin", "/api/models", Map.of("providerCode", "openai", "modelIdentifier", "gpt-5-nano-2"), 201);
        assertThat(doPost("creator", "/api/models", Map.of("providerCode", "openai", "modelIdentifier", "gpt-x"), 403)
                .path("message").asText()).contains("Admin").contains("Ask an admin");
        doPost("analyst", "/api/models/" + modelId("gpt-6-luna") + "/pricing", Map.of("inputPricePerMtok", 1, "outputPricePerMtok", 1), 403);
        doPatch("consumer", "/api/providers/openai", Map.of("enabled", false), 403);
    }

    @Test
    void adminCreatesUsersAndAssignsRoles() throws Exception {
        JsonNode u = doPost("admin", "/api/users", Map.of("username", "tmpanalyst", "displayName", "Temp Analyst (demo)",
                "password", "password123", "roles", List.of("CONSUMER")), 201);
        long id = u.path("id").asLong();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/analytics/usage")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic("tmpanalyst", "password123")))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(403));
        doPut("admin", "/api/users/" + id + "/roles", List.of("ANALYST"), 200);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/analytics/usage")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic("tmpanalyst", "password123")))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(200));
        doPost("admin", "/api/users", Map.of("username", "tmpanalyst", "displayName", "dup", "password", "password123", "roles", List.of("CONSUMER")), 409);
        long adminId = jdbc.sql("SELECT id FROM users WHERE username='admin'").query(Long.class).single();
        doPut("admin", "/api/users/" + adminId + "/roles", List.of("CONSUMER"), 400); // can't drop own admin
    }

    @Test
    void consumerCannotOverrideApprovedPromptFormatOrSchemaAndTextRejectsSchema() throws Exception {
        long luna = modelId("gpt-6-luna");
        JsonNode schema = mapper.readTree(SCHEMA);
        long jsonPromptId = doPost("creator", "/api/prompts", Map.of(
                "name", "Approved JSON", "userTemplate", "Extract {{x}}", "outputFormat", "JSON", "outputSchema", schema), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + jsonPromptId + "/status", Map.of("status", "APPROVED"), 200);

        long textPromptId = doPost("creator", "/api/prompts", Map.of(
                "name", "Approved Text", "userTemplate", "Summarize {{x}}", "outputFormat", "TEXT"), 201).path("id").asLong();
        doPut("creator", "/api/prompts/" + textPromptId + "/status", Map.of("status", "APPROVED"), 200);

        // Consumer cannot override format or schema, nor drop a required schema
        doPost("consumer", "/api/experiments", Map.of("promptId", jsonPromptId, "values", Map.of("x", "hi"),
                "modelIds", List.of(luna), "outputFormat", "TEXT"), 403);
        doPost("consumer", "/api/experiments", Map.of("promptId", jsonPromptId, "values", Map.of("x", "hi"),
                "modelIds", List.of(luna), "outputFormat", "JSON",
                "outputSchema", mapper.readTree("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}")), 403);
        Map<String, Object> dropSchema = new HashMap<>();
        dropSchema.put("promptId", jsonPromptId);
        dropSchema.put("values", Map.of("x", "hi"));
        dropSchema.put("modelIds", List.of(luna));
        dropSchema.put("outputFormat", "JSON");
        dropSchema.put("outputSchema", null);
        doPost("consumer", "/api/experiments", dropSchema, 403);
        doPost("consumer", "/api/experiments", Map.of("promptId", textPromptId, "values", Map.of("x", "hi"),
                "modelIds", List.of(luna), "outputSchema", schema), 403);

        // Consumer executing with matching or omitted format/schema succeeds
        doPost("consumer", "/api/experiments?wait=true", Map.of("promptId", jsonPromptId, "values", Map.of("x", "hi"),
                "modelIds", List.of(luna), "outputFormat", "JSON", "outputSchema", schema), 202);

        // Authors cannot attach outputSchema when format is TEXT, and null modelIds return 400
        doPost("creator", "/api/experiments", Map.of("promptId", textPromptId, "values", Map.of("x", "hi"),
                "modelIds", List.of(luna), "outputSchema", schema), 400);
        doPost("creator", "/api/experiments", Map.of("userTemplate", "Hello", "modelIds", List.of(luna),
                "outputFormat", "TEXT", "outputSchema", schema), 400);
        doPost("creator", "/api/experiments", Map.of("userTemplate", "Hello", "modelIds", Arrays.asList((Long) null)), 400);
    }

    @Test
    void multiRoleUnionGrantsCombinedPermissionsWithoutContradictions() throws Exception {
        long luna = modelId("gpt-6-luna");
        long claude = modelId("claude-haiku-5-5");

        // Create a dedicated user starting with PROMPT_WRITER only
        long uid = doPost("admin", "/api/users", Map.of("username", "tmpmulti", "displayName", "Multi Role",
                "password", PW, "roles", List.of("PROMPT_WRITER")), 201).path("id").asLong();

        // PROMPT_WRITER alone cannot create prompts, read analytics, use admin endpoints, or approve prompts
        assertThat(doPost("tmpmulti", "/api/prompts", Map.of("name", "Blocked Create", "userTemplate", "hi"), 403)
                .path("message").asText()).contains("Prompt Creator").contains("Ask an admin");
        doGet("tmpmulti", "/api/analytics/usage", 403);
        doGet("tmpmulti", "/api/users", 403);

        // Grant PROMPT_CREATOR in addition to PROMPT_WRITER: can still edit existing prompts AND now create/approve own prompts
        doPut("admin", "/api/users/" + uid + "/roles", List.of("PROMPT_WRITER", "PROMPT_CREATOR"), 200);
        long ownPromptId = doPost("tmpmulti", "/api/prompts",
                Map.of("name", "Writer Created", "userTemplate", "Hello {{name}}"), 201).path("id").asLong();
        doPut("tmpmulti", "/api/prompts/" + ownPromptId + "/status", Map.of("status", "APPROVED"), 200);
        doGet("tmpmulti", "/api/analytics/usage", 403); // still not ANALYST

        // Also grant ANALYST: keeps creator/writer rights AND gains analytics + all-user history
        doPut("admin", "/api/users/" + uid + "/roles", List.of("PROMPT_WRITER", "PROMPT_CREATOR", "ANALYST"), 200);
        doGet("tmpmulti", "/api/analytics/usage", 200);
        doPost("tmpmulti", "/api/compare-chats", Map.of("title", "Multi Compare", "modelIds", List.of(luna, claude)), 201);
        doGet("tmpmulti", "/api/users", 403); // still not ADMIN

        // Also grant ADMIN: keeps all previous rights AND gains user/model/settings admin access
        doPut("admin", "/api/users/" + uid + "/roles", List.of("PROMPT_WRITER", "PROMPT_CREATOR", "ANALYST", "ADMIN"), 200);
        doGet("tmpmulti", "/api/users", 200);
        doPut("tmpmulti", "/api/settings", Map.of("execution.timeout_seconds", "90"), 200);
    }
}
