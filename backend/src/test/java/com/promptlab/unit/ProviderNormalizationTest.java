package com.promptlab.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promptlab.config.AppProperties;
import com.promptlab.providers.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Token usage normalisation and request shaping, without network calls. */
class ProviderNormalizationTest {
    final AppProperties props = AppProperties.of("live", "sk-test", "", "https://example.invalid/v1");
    final ObjectMapper om = new ObjectMapper();

    ProviderRequest req(String fmt, boolean schema) throws Exception {
        return new ProviderRequest("openai", "gpt-6-luna", "sys", List.of(ChatMessage.user("hi")), fmt,
                schema ? om.readTree("{\"type\":\"object\"}") : null, 100, true, true);
    }

    @Test
    void normalisesOpenAiUsage() throws Exception {
        OpenAiAdapter a = new OpenAiAdapter(props);
        String body = """
                {"id":"chatcmpl-1","model":"gpt-6-luna","choices":[{"message":{"role":"assistant","content":"{\\"ok\\":true}"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":120,"completion_tokens":30,"total_tokens":150,
                          "prompt_tokens_details":{"cached_tokens":20},"completion_tokens_details":{"reasoning_tokens":10}}}""";
        ProviderResult r = invokeParse(a, req("JSON", true), 200, body);
        assertThat(r.text()).isEqualTo("{\"ok\":true}");
        assertThat(r.usage()).isEqualTo(new TokenUsage(120, 30, 20, 10, UsageSource.PROVIDER));
        assertThat(r.usage().totalTokens()).isEqualTo(150);
        assertThat(r.structuredOutputMode()).isEqualTo("NATIVE_SCHEMA");
        assertThat(r.metadata()).containsEntry("finishReason", "stop").containsEntry("responseId", "chatcmpl-1");
    }

    @Test
    void estimatesWhenProviderOmitsUsageAndLabelsIt() throws Exception {
        OpenAiAdapter a = new OpenAiAdapter(props);
        ProviderResult r = invokeParse(a, req("TEXT", false), 200,
                "{\"choices\":[{\"message\":{\"content\":\"hello there\"},\"finish_reason\":\"stop\"}]}");
        assertThat(r.usage().source()).isEqualTo(UsageSource.ESTIMATED);
        assertThat(r.usage().outputTokens()).isGreaterThan(0);
    }

    @Test
    void mapsProviderErrors() throws Exception {
        OpenAiAdapter a = new OpenAiAdapter(props);
        assertThatThrownBy(() -> invokeParse(a, req("TEXT", false), 401, "{\"error\":{\"message\":\"bad key\"}}"))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.type()).isEqualTo(ProviderException.Type.AUTHENTICATION));
        assertThatThrownBy(() -> invokeParse(a, req("TEXT", false), 429, "{\"error\":{\"message\":\"slow down\"}}"))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.type()).isEqualTo(ProviderException.Type.RATE_LIMIT));
    }

    @Test
    void missingKeysFailClearlyInLiveAdapters() {
        AppProperties none = AppProperties.of("live", "", "", "https://example.invalid/v1");
        ProviderRequest r = new ProviderRequest("openai", "m", null, List.of(ChatMessage.user("x")), "TEXT", null, 10, false, false);
        assertThatThrownBy(() -> new OpenAiAdapter(none).execute(r))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.type()).isEqualTo(ProviderException.Type.MISSING_CREDENTIALS));
        assertThatThrownBy(() -> new AnthropicAdapter(none).execute(r))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.type()).isEqualTo(ProviderException.Type.MISSING_CREDENTIALS));
    }

    @Test
    void structuredModesReflectRealCapabilities() throws Exception {
        assertThat(invokeMode(OpenAiAdapter.class, req("JSON", true))).isEqualTo("NATIVE_SCHEMA");
        ProviderRequest noSchema = req("JSON", false);
        assertThat(invokeMode(OpenAiAdapter.class, noSchema)).isEqualTo("JSON_MODE");
        assertThat(invokeMode(AnthropicAdapter.class, noSchema)).isEqualTo("PROMPT_ONLY"); // no schemaless JSON mode
        assertThat(invokeMode(AnthropicAdapter.class, req("TEXT", false))).isEqualTo("NONE");
    }

    @Test
    void demoAdapterIsDeterministicAndLabelled() throws Exception {
        DemoAdapter d = new DemoAdapter();
        ProviderRequest r = new ProviderRequest("anthropic", "claude-haiku-5-5", "sys",
                List.of(ChatMessage.user("Employee Name: Meera Iyer\nGross Salary: 1850000")), "JSON",
                om.readTree("{\"type\":\"object\",\"properties\":{\"employee_name\":{\"type\":\"string\"},\"gross_salary\":{\"type\":\"number\"}}}"),
                100, true, false);
        ProviderResult a = d.execute(r), b = d.execute(r);
        assertThat(a.text()).isEqualTo(b.text());
        assertThat(a.demo()).isTrue();
        assertThat(a.usage().source()).isEqualTo(UsageSource.DEMO);
        assertThat(om.readTree(a.text()).path("employee_name").asText()).isEqualTo("Meera Iyer");
        assertThat(om.readTree(a.text()).path("gross_salary").asDouble()).isEqualTo(1850000d);
    }

    @Test
    void consecutiveUserTurnsPreserveTurnBoundaryInsteadOfMerging() {
        OpenAiAdapter a = new OpenAiAdapter(props);
        ProviderRequest r = new ProviderRequest("openai", "gpt-6-luna", "sys",
                List.of(ChatMessage.user("hi how are you"), ChatMessage.user("what did I ask previously?")),
                "TEXT", null, 100, false, false);
        var normalized = invokeVisibleForTest(a, r);
        assertThat(normalized).hasSize(3);
        assertThat(normalized.get(0)).isEqualTo(ChatMessage.user("hi how are you"));
        assertThat(normalized.get(1).role()).isEqualTo("assistant");
        assertThat(normalized.get(2)).isEqualTo(ChatMessage.user("what did I ask previously?"));
    }

    // package-private helpers are reached through small reflection shims to keep production visibility tight
    @SuppressWarnings("unchecked")
    static List<ChatMessage> invokeVisibleForTest(OpenAiAdapter a, ProviderRequest r) {
        try {
            var m = OpenAiAdapter.class.getDeclaredMethod("visibleForTest", ProviderRequest.class);
            m.setAccessible(true);
            return (List<ChatMessage>) m.invoke(a, r);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static ProviderResult invokeParse(OpenAiAdapter a, ProviderRequest r, int status, String body) throws Exception {
        var m = OpenAiAdapter.class.getDeclaredMethod("parse", ProviderRequest.class, int.class, String.class, String.class);
        m.setAccessible(true);
        try {
            return (ProviderResult) m.invoke(a, r, status, body, invokeMode(OpenAiAdapter.class, r));
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    static String invokeMode(Class<?> c, ProviderRequest r) throws Exception {
        var m = c.getDeclaredMethod("structuredMode", ProviderRequest.class);
        m.setAccessible(true);
        return (String) m.invoke(null, r);
    }
}
