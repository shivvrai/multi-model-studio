package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.DbUserDetailsService;
import com.promptlab.prompts.PromptService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Test 1: prompt creation, editing, immutable versioning and variable validation. */
class PromptLibraryIT extends TestSupport {
    @Autowired PromptService promptService;
    @Autowired DbUserDetailsService userDetails;

    Map<String, Object> body(String name, String template) {
        return Map.of("name", name, "description", "synthetic", "systemInstructions", "Be precise.", "userTemplate", template,
                "variables", List.of(Map.of("name", "document_text", "required", true),
                        Map.of("name", "tone", "required", false, "defaultValue", "neutral")),
                "outputFormat", "JSON", "outputSchema", mapperRead(SCHEMA));
    }

    Object mapperRead(String s) {
        try { return mapper.readTree(s); } catch (Exception e) { throw new RuntimeException(e); }
    }

    @Test
    void createEditVersionAndList() throws Exception {
        JsonNode p = doPost("creator", "/api/prompts", body("Payslip v", "Extract {{employee_name}} from {{document_text}} in a {{tone}} tone"), 201);
        long id = p.path("id").asLong();
        assertThat(p.path("status").asText()).isEqualTo("DRAFT");
        assertThat(p.path("currentVersion").path("versionNumber").asInt()).isEqualTo(1);
        // undeclared {{employee_name}} is auto-added as a required variable
        assertThat(p.path("currentVersion").path("variables").findValuesAsText("name")).containsExactly("document_text", "tone", "employee_name");

        // metadata-only change keeps the version
        JsonNode same = doPut("creator", "/api/prompts/" + id, Map.of("description", "changed"), 200);
        assertThat(same.path("currentVersion").path("versionNumber").asInt()).isEqualTo(1);

        // content change creates version 2; version 1 stays untouched
        JsonNode v2 = doPut("creator", "/api/prompts/" + id, Map.of("userTemplate", "NEW {{document_text}}", "changeNote", "simpler"), 200);
        assertThat(v2.path("currentVersion").path("versionNumber").asInt()).isEqualTo(2);
        JsonNode versions = doGet("creator", "/api/prompts/" + id + "/versions", 200);
        assertThat(versions).hasSize(2);
        assertThat(doGet("creator", "/api/prompts/" + id + "/versions/1", 200).path("userTemplate").asText())
                .startsWith("Extract {{employee_name}}");

        // re-submitting identical content does not create a version
        doPut("creator", "/api/prompts/" + id, Map.of("userTemplate", "NEW {{document_text}}"), 200);
        assertThat(doGet("creator", "/api/prompts/" + id + "/versions", 200)).hasSize(2);

        assertThat(doGet("creator", "/api/prompts?q=Payslip", 200).path("total").asInt()).isEqualTo(1);
    }

    @Test
    void reportsMissingVariablesAndAppliesDefaults() throws Exception {
        long id = doPost("creator", "/api/prompts", body("Vars", "Doc {{document_text}} for {{employee_name}} tone {{tone}}"), 201).path("id").asLong();
        JsonNode err = doPost("creator", "/api/prompts/" + id + "/resolve", Map.of("values", Map.of("document_text", "x")), 400);
        assertThat(err.path("code").asText()).isEqualTo("MISSING_VARIABLES");
        assertThat(err.path("message").asText()).contains("employee_name").doesNotContain("tone");
        JsonNode ok = doPost("creator", "/api/prompts/" + id + "/resolve",
                Map.of("values", Map.of("document_text", "x", "employee_name", "Meera")), 200);
        assertThat(ok.path("user").asText()).isEqualTo("Doc x for Meera tone neutral");
    }

    @Test
    void rejectsInvalidSchemasAndVariableNames() throws Exception {
        Map<String, Object> bad = Map.of("name", "Bad", "userTemplate", "x", "outputFormat", "JSON", "outputSchema", Map.of("type", "objekt"));
        assertThat(doPost("creator", "/api/prompts", bad, 400).path("code").asText()).isEqualTo("INVALID_SCHEMA");
        Map<String, Object> badVar = Map.of("name", "BadVar", "userTemplate", "x", "variables", List.of(Map.of("name", "1bad", "required", true)));
        doPost("creator", "/api/prompts", badVar, 400);
        doPost("creator", "/api/prompts", Map.of("name", "NoTemplate"), 400);
    }

    @Test
    void concurrentPromptUpdatesSerializeWithoutConflict() throws Exception {
        long id = doPost("creator", "/api/prompts", Map.of("name", "Concurrent", "userTemplate", "v0 {{x}}"), 201).path("id").asLong();
        AuthUser creator = (AuthUser) userDetails.loadUserByUsername("creator");
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                final int n = i;
                futures.add(CompletableFuture.runAsync(() -> {
                    ready.countDown();
                    try { start.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    promptService.update(creator, id, null, null,
                            new PromptService.Content("sys", "v" + n + " {{x}}", List.of(), "TEXT", null), "race-" + n);
                }, pool));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(doGet("creator", "/api/prompts/" + id + "/versions", 200)).hasSize(5);
    }
}
