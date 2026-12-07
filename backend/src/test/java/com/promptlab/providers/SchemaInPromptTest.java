package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Models without native structured output must still see the JSON Schema, or they guess field names and enum casing. */
class SchemaInPromptTest {
    final OpenAiAdapter openai = new OpenAiAdapter(AppProperties.of("live", "sk-test", "", "https://example.invalid/v1"));
    final JsonNode schema = read("""
            {"type":"object","required":["priority","sentiment"],
             "properties":{"priority":{"enum":["low","medium","high"]},"sentiment":{"enum":["positive","neutral","negative"]}}}""");

    static JsonNode read(String s) {
        try { return Jsons.MAPPER.readTree(s); } catch (Exception e) { throw new RuntimeException(e); }
    }

    ProviderRequest req(JsonNode schema, boolean nativeSchema, boolean jsonMode) {
        return new ProviderRequest("openai", "m", "Triage tickets.", List.of(ChatMessage.user("hi")), "JSON", schema, 100,
                nativeSchema, jsonMode);
    }

    String system(ProviderRequest r) { return openai.buildBody(r).path("messages").get(0).path("content").asText(); }

    @Test
    void promptOnlyAndJsonModeCarryTheSchemaAndExactEnumValues() {
        for (ProviderRequest r : List.of(req(schema, false, false), req(schema, false, true))) {
            String sys = system(r);
            assertThat(sys).startsWith("Triage tickets.").contains(Conversations.JSON_INSTRUCTION)
                    .contains("<json_schema>").contains("\"priority\"").contains("\"high\"").contains("\"negative\"")
                    .contains("case-sensitive");
        }
        assertThat(OpenAiAdapter.structuredMode(req(schema, false, true))).isEqualTo("JSON_MODE");
        assertThat(OpenAiAdapter.structuredMode(req(schema, false, false))).isEqualTo("PROMPT_ONLY");
    }

    @Test
    void nativeSchemaIsNotSentTwice() {
        ProviderRequest r = req(schema, true, true);
        assertThat(system(r)).doesNotContain("<json_schema>").contains(Conversations.JSON_INSTRUCTION);
        assertThat(openai.buildBody(r).path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(Conversations.jsonInstruction(r, "NATIVE_SCHEMA")).isEqualTo(Conversations.JSON_INSTRUCTION);
    }

    @Test
    void noSchemaMeansNoSchemaBlock() {
        ProviderRequest r = req(null, false, false);
        assertThat(system(r)).doesNotContain("<json_schema>").endsWith(Conversations.JSON_INSTRUCTION);
        assertThat(Conversations.jsonInstruction(r, "PROMPT_ONLY")).isEqualTo(Conversations.JSON_INSTRUCTION);
    }
}
