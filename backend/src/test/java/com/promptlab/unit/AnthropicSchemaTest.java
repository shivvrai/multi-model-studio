package com.promptlab.unit;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.providers.AnthropicAdapter;
import com.promptlab.seed.SamplePrompts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Anthropic structured outputs answer 400 for numeric/string/array-size constraints and need additionalProperties=false.
 * The adapter sends an adapted copy; PromptLab still validates the response against the original schema.
 */
class AnthropicSchemaTest {
    static final List<String> REJECTED = List.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
            "minLength", "maxLength", "maxItems", "uniqueItems", "minProperties", "maxProperties", "oneOf", "$schema");

    @Test
    void movesUnsupportedConstraintsIntoDescriptions() {
        JsonNode original = Jsons.read("""
                {"$schema": "https://json-schema.org/draft/2020-12/schema", "type": "object",
                 "properties": {
                   "confidence": {"type": "number", "minimum": 0, "maximum": 1, "description": "How sure"},
                   "reasons": {"type": "array", "minItems": 2, "maxItems": 3, "items": {"type": "string", "maxLength": 80}},
                   "address": {"type": "object", "properties": {"pin": {"type": "string", "minLength": 6}}},
                   "kind": {"oneOf": [{"type": "string"}, {"type": "null"}]}
                 },
                 "required": ["confidence"]}""");
        String before = original.toString();
        Set<String> moved = new TreeSet<>();
        JsonNode wire = AnthropicAdapter.wireSchema(original, moved);

        assertThat(original.toString()).as("the stored schema is untouched").isEqualTo(before);
        assertNoRejectedKeywords(wire);
        assertThat(wire.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(wire.path("properties").path("address").path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(wire.path("properties").path("confidence").path("description").asText()).isEqualTo("How sure {minimum: 0, maximum: 1}");
        assertThat(wire.path("properties").path("reasons").path("minItems").asInt()).isEqualTo(1);
        assertThat(wire.path("properties").path("kind").has("anyOf")).isTrue();
        assertThat(moved).contains("minimum", "maximum", "maxItems", "maxLength", "minLength", "minItems", "oneOf");
    }

    @Test
    void everyShippedSampleSchemaIsAccepted() {
        for (SamplePrompts.Sample s : SamplePrompts.load()) {
            if (s.outputSchema() != null) assertNoRejectedKeywords(AnthropicAdapter.wireSchema(s.outputSchema(), null));
        }
    }

    static void assertNoRejectedKeywords(JsonNode n) {
        if (n.isObject()) {
            n.fieldNames().forEachRemaining(k -> {
                assertThat(REJECTED.contains(k)).as("keyword " + k).isFalse();
                if (k.equals("minItems")) assertThat(n.get(k).asInt()).isLessThanOrEqualTo(1);
            });
            if (n.has("properties") || "object".equals(n.path("type").asText()))
                assertThat(n.path("additionalProperties").asBoolean(true)).as("additionalProperties false").isFalse();
            n.fields().forEachRemaining(e -> {
                if (e.getKey().equals("properties")) e.getValue().forEach(AnthropicSchemaTest::assertNoRejectedKeywords);
                else assertNoRejectedKeywords(e.getValue());
            });
        } else if (n.isArray()) {
            n.forEach(AnthropicSchemaTest::assertNoRejectedKeywords);
        }
    }
}
