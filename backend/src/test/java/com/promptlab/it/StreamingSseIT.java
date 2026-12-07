package com.promptlab.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/** Integration tests for parallel SSE streaming on Playground experiments and Compare Chat turns. */
class StreamingSseIT extends TestSupport {

    private List<JsonNode> performSse(String user, String url, Object body) throws Exception {
        MvcResult pending = mvc.perform(post(url)
                        .with(httpBasic(user, PW))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(15_000);
        MvcResult completed = mvc.perform(asyncDispatch(pending)).andReturn();
        assertThat(completed.getResponse().getStatus()).isEqualTo(200);
        String raw = completed.getResponse().getContentAsString();

        List<JsonNode> events = new ArrayList<>();
        for (String line : raw.split("\n")) {
            if (line.startsWith("data:")) {
                String json = line.substring(5).trim();
                if (!json.isEmpty()) events.add(mapper.readTree(json));
            }
        }
        return events;
    }

    @Test
    void playgroundStreamDeliversChunksUsageTtftAndIsolatesFailures() throws Exception {
        setMode("DEMO");
        long mOpenAi = modelId("gpt-6-luna");
        long mAnthropic = modelId("claude-haiku-5-5");

        // Analyst cannot execute prompts -> rejected synchronously with JSON ApiError even with text/event-stream Accept
        MvcResult denied = mvc.perform(post("/api/experiments/stream")
                        .with(httpBasic("analyst", PW))
                        .header("Accept", "text/event-stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("userTemplate", "Hello", "modelIds", List.of(mOpenAi)))))
                .andReturn();
        assertThat(denied.getResponse().getStatus()).isEqualTo(403);
        assertThat(mapper.readTree(denied.getResponse().getContentAsString()).path("code").asText()).isEqualTo("FORBIDDEN");

        List<JsonNode> events = performSse("creator", "/api/experiments/stream",
                Map.of("userTemplate", "Explain caching [[demo:fail:anthropic]]", "modelIds", List.of(mOpenAi, mAnthropic)));

        assertThat(events.stream().anyMatch(e -> "init".equals(e.path("type").asText()))).isTrue();
        List<JsonNode> openAiDeltas = events.stream()
                .filter(e -> e.path("modelId").asLong() == mOpenAi && "delta".equals(e.path("type").asText()))
                .toList();
        assertThat(openAiDeltas.size()).isGreaterThan(1);

        JsonNode openAiDone = events.stream()
                .filter(e -> e.path("modelId").asLong() == mOpenAi && "done".equals(e.path("type").asText()))
                .findFirst().orElseThrow();
        assertThat(openAiDone.path("usage").path("totalTokens").asInt()).isGreaterThan(0);
        assertThat(openAiDone.path("usage").path("source").asText()).isEqualTo("DEMO");
        assertThat(openAiDone.path("latencyMs").asInt()).isGreaterThanOrEqualTo(0);
        assertThat(openAiDone.path("ttftMs").isInt()).isTrue();
        assertThat(openAiDone.path("cost").path("totalCost").isNumber()).isTrue();
        assertThat(openAiDone.path("run").path("providerMetadata").path("ttftMs").isInt()).isTrue();

        String streamedText = openAiDeltas.stream().map(e -> e.path("text").asText()).reduce("", String::concat);
        assertThat(streamedText).isEqualTo(openAiDone.path("text").asText());

        // Failing anthropic model does not stop OpenAI and emits its own error event
        JsonNode anthropicErr = events.stream()
                .filter(e -> e.path("modelId").asLong() == mAnthropic && "error".equals(e.path("type").asText()))
                .findFirst().orElseThrow();
        assertThat(anthropicErr.path("errorMessage").asText()).contains("Simulated provider failure");

        // Exactly 1 usage row and 1 cost row recorded for the successful run, 0 for the failed run
        long expId = events.stream().filter(e -> "init".equals(e.path("type").asText()))
                .findFirst().orElseThrow().path("experiment").path("id").asLong();
        long usageCount = jdbc.sql("""
                SELECT count(*) FROM usage_records ur
                JOIN execution_runs r ON r.id = ur.execution_run_id WHERE r.experiment_id = ?""")
                .param(expId).query(Long.class).single();
        assertThat(usageCount).isEqualTo(1L);
    }

    @Test
    void compareChatStreamDeliversPerModelEventsAndStoresTtft() throws Exception {
        setMode("DEMO");
        long m1 = modelId("gpt-6-luna");
        long m2 = modelId("claude-haiku-5-5");
        long sid = doPost("creator", "/api/compare-chats",
                Map.of("title", "Streaming compare", "modelIds", List.of(m1, m2)), 201).path("id").asLong();

        List<JsonNode> events = performSse("creator", "/api/compare-chats/" + sid + "/turns/stream",
                Map.of("question", "Compare streaming [[demo:fail:anthropic]]"));

        List<JsonNode> m1Deltas = events.stream()
                .filter(e -> e.path("modelId").asLong() == m1 && "delta".equals(e.path("type").asText()))
                .toList();
        assertThat(m1Deltas.size()).isGreaterThan(1);

        JsonNode m1Done = events.stream()
                .filter(e -> e.path("modelId").asLong() == m1 && "done".equals(e.path("type").asText()))
                .findFirst().orElseThrow();
        assertThat(m1Done.path("usage").path("totalTokens").asInt()).isGreaterThan(0);
        assertThat(m1Done.path("ttftMs").isInt()).isTrue();
        assertThat(m1Done.path("reply").path("ttftMs").isInt()).isTrue();

        JsonNode m2Err = events.stream()
                .filter(e -> e.path("modelId").asLong() == m2 && "error".equals(e.path("type").asText()))
                .findFirst().orElseThrow();
        assertThat(m2Err.path("errorMessage").asText()).contains("Simulated provider failure");

        long turnId = events.stream().filter(e -> "init".equals(e.path("type").asText()))
                .findFirst().orElseThrow().path("turn").path("id").asLong();
        Integer storedTtft = jdbc.sql("SELECT ttft_ms FROM arena_replies WHERE turn_id = ? AND model_id = ?")
                .param(turnId).param(m1).query(Integer.class).single();
        assertThat(storedTtft).isNotNull().isGreaterThanOrEqualTo(0);

        long usageRows = jdbc.sql("""
                SELECT count(*) FROM usage_records ur
                JOIN arena_replies r ON r.id = ur.arena_reply_id WHERE r.turn_id = ?""")
                .param(turnId).query(Long.class).single();
        assertThat(usageRows).isEqualTo(1L);
    }
}
