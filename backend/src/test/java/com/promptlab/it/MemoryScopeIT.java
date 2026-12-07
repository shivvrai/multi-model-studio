package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests 10 and 12: thread persistence, memory CRUD/search and scope isolation. */
class MemoryScopeIT extends TestSupport {

    long mem(String user, String scope, String content, Long projectId, Long threadId) throws Exception {
        Map<String, Object> b = new java.util.HashMap<>(Map.of("scope", scope, "category", "NOTE", "content", content));
        if (projectId != null) b.put("projectId", projectId);
        if (threadId != null) b.put("threadId", threadId);
        return doPost(user, "/api/memories", b, 201).path("id").asLong();
    }

    @Test
    void scopesAreIsolated() throws Exception {
        long t = doPost("creator", "/api/threads", Map.of("title", "private"), 201).path("id").asLong();
        long userMem = mem("creator", "USER", "creator prefers INR lakhs formatting", null, null);
        long threadMem = mem("creator", "THREAD", "thread-only note about lakhs", null, t);
        long projMem = mem("creator", "PROJECT", "project uses lakhs in reports", projectId(), null);
        long wsMem = mem("admin", "WORKSPACE", "workspace glossary: lakhs = 100,000", null, null);
        // non-admins cannot create WORKSPACE memories
        doPost("creator", "/api/memories", Map.of("scope", "WORKSPACE", "category", "NOTE", "content", "x"), 403);
        doPost("writer", "/api/memories", Map.of("scope", "WORKSPACE", "category", "NOTE", "content", "x"), 403);
        doPost("consumer", "/api/memories", Map.of("scope", "WORKSPACE", "category", "NOTE", "content", "x"), 403);

        assertThat(doGet("creator", "/api/memories?q=lakhs", 200).path("total").asInt()).isEqualTo(4);
        // another project member: project + workspace only
        assertThat(doGet("writer", "/api/memories?q=lakhs", 200).path("items").findValuesAsText("id"))
                .containsExactlyInAnyOrder(String.valueOf(projMem), String.valueOf(wsMem));
        // admin cannot read other users' private memories either
        doGet("admin", "/api/memories/" + userMem, 404);
        doGet("admin", "/api/memories/" + threadMem, 404);
        doGet("admin", "/api/memories/" + projMem, 200);
        // non-member of the project
        jdbc.sql("DELETE FROM project_members WHERE user_id = (SELECT id FROM users WHERE username='consumer')").update();
        assertThat(doGet("consumer", "/api/memories?q=lakhs", 200).path("items").findValuesAsText("id")).containsExactly(String.valueOf(wsMem));
        doPost("consumer", "/api/memories", Map.of("scope", "PROJECT", "category", "NOTE", "content", "x", "projectId", projectId()), 403);
        doPost("consumer", "/api/memories", Map.of("scope", "THREAD", "category", "NOTE", "content", "x", "threadId", t), 404);
        // threads are private
        doGet("writer", "/api/threads/" + t, 404);
        // editing is owner-only (or admin for project), while WORKSPACE memories are admin-only even for edit/delete
        doPatch("writer", "/api/memories/" + projMem, Map.of("content", "hijack"), 403);
        doPatch("admin", "/api/memories/" + projMem, Map.of("pinned", true), 200);
        doPatch("creator", "/api/memories/" + wsMem, Map.of("content", "creator edit"), 403);
        doDelete("creator", "/api/memories/" + wsMem, 403);
        doDelete("writer", "/api/memories/" + wsMem, 403);
        doPatch("admin", "/api/memories/" + wsMem, Map.of("pinned", true), 200);
        doDelete("admin", "/api/memories/" + wsMem, 204);
    }

    @Test
    void memoryLifecycle() throws Exception {
        long id = mem("creator", "USER", "Remember to use synthetic employee IDs only", null, null);
        JsonNode m = doPatch("creator", "/api/memories/" + id, Map.of("content", "Use synthetic employee IDs only (EMP-xxxx)", "category", "CONSTRAINT"), 200);
        assertThat(m.path("category").asText()).isEqualTo("CONSTRAINT");
        assertThat(doPatch("creator", "/api/memories/" + id, Map.of("pinned", true), 200).path("pinned").asBoolean()).isTrue();
        assertThat(doPatch("creator", "/api/memories/" + id, Map.of("pinned", false), 200).path("pinned").asBoolean()).isFalse();
        doPatch("creator", "/api/memories/" + id, Map.of("active", false), 200);
        assertThat(doGet("creator", "/api/memories?q=synthetic", 200).path("total").asInt()).isZero();
        assertThat(doGet("creator", "/api/memories?q=synthetic&includeInactive=true", 200).path("total").asInt()).isEqualTo(1);
        doDelete("creator", "/api/memories/" + id, 204);
        doGet("creator", "/api/memories/" + id, 404);
    }

    @Test
    void threadsPersistAndMessagesCanBeSavedAsMemory() throws Exception {
        setMode("DEMO");
        long t = doPost("creator", "/api/threads", Map.of("title", "Draft", "projectId", projectId()), 201).path("id").asLong();
        JsonNode turn = doPost("creator", "/api/threads/" + t + "/messages",
                Map.of("content", "Net salary must equal gross minus deductions", "modelId", modelId("gpt-6-luna")), 200);
        long userMsg = turn.path("userMessage").path("id").asLong();
        assertThat(turn.path("assistantMessage").path("demo").asBoolean()).isTrue();
        doPatch("creator", "/api/threads/" + t, Map.of("title", "Validation rules"), 200);
        doPut("creator", "/api/threads/" + t + "/summary", Map.of("summary", "We validate net = gross - deductions."), 200);

        JsonNode saved = doPost("creator", "/api/messages/" + userMsg + "/memories", Map.of("scope", "PROJECT", "category", "CONSTRAINT"), 201);
        assertThat(saved.path("projectId").asLong()).isEqualTo(projectId());
        assertThat(saved.path("sourceMessageId").asLong()).isEqualTo(userMsg);
        doPost("writer", "/api/messages/" + userMsg + "/memories", Map.of("scope", "USER", "category", "NOTE"), 404);

        JsonNode reread = doGet("creator", "/api/threads/" + t, 200);
        assertThat(reread.path("thread").path("title").asText()).isEqualTo("Validation rules");
        assertThat(reread.path("thread").path("summary").asText()).contains("net = gross");
        assertThat(reread.path("messages")).hasSize(2);
        assertThat(doGet("creator", "/api/threads", 200).path("items").findValuesAsText("title")).contains("Validation rules");

        // "Project memory:" needs a project-linked thread
        long loose = doPost("creator", "/api/threads", Map.of("title", "loose"), 201).path("id").asLong();
        JsonNode cmd = doPost("creator", "/api/threads/" + loose + "/messages",
                Map.of("content", "Project memory: employer names are fictional", "modelId", modelId("gpt-6-luna")), 200);
        assertThat(cmd.path("command").path("error").asText()).contains("not linked to a project");
        JsonNode rem = doPost("creator", "/api/threads/" + loose + "/messages",
                Map.of("content", "Remember: I like short answers", "modelId", modelId("gpt-6-luna")), 200);
        assertThat(rem.path("command").path("memory").path("scope").asText()).isEqualTo("USER");
        // ordinary messages are never auto-saved
        assertThat(doGet("creator", "/api/memories", 200).path("total").asInt()).isEqualTo(2);
    }
}
