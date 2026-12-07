package com.promptlab.json;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.networknt.schema.*;
import com.promptlab.common.ApiException;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side JSON syntax parsing and JSON Schema (draft 2020-12) validation.
 * Syntax and schema results are reported separately; a provider being asked for JSON proves nothing.
 */
@Service
public class JsonValidationService {
    private static final ObjectMapper STRICT = JsonMapper.builder()
            .disable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .build();
    private static final Pattern FENCE = Pattern.compile("^```(?:json|JSON)?\\s*\\n(.*?)\\n?```\\s*$", Pattern.DOTALL);
    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    public enum ParseStatus { NOT_APPLICABLE, VALID, INVALID }
    public enum SchemaStatus { NOT_APPLICABLE, VALID, INVALID, SKIPPED }

    public record Result(ParseStatus parseStatus, String parseError, boolean extractedFromCodeFence, JsonNode parsed,
                         SchemaStatus schemaStatus, List<String> schemaErrors) {}

    /**
     * Parse {@code text} as JSON (strictly, one document). If the whole text is a single markdown code fence,
     * the fenced body is parsed and {@code extractedFromCodeFence} is reported, so the UI can show it was unwrapped.
     */
    public Result validate(String text, JsonNode schema) {
        if (text == null || text.isBlank()) {
            return new Result(ParseStatus.INVALID, "Output is empty", false, null,
                    schema == null ? SchemaStatus.NOT_APPLICABLE : SchemaStatus.SKIPPED, List.of());
        }
        String candidate = text.strip();
        boolean fenced = false;
        Matcher m = FENCE.matcher(candidate);
        if (m.matches()) {
            candidate = m.group(1).strip();
            fenced = true;
        }
        JsonNode parsed;
        try {
            parsed = parseStrict(candidate);
        } catch (JsonProcessingException e) {
            String loc = e.getLocation() == null ? "" : " (line " + e.getLocation().getLineNr() + ", column " + e.getLocation().getColumnNr() + ")";
            return new Result(ParseStatus.INVALID, e.getOriginalMessage() + loc, fenced, null,
                    schema == null ? SchemaStatus.NOT_APPLICABLE : SchemaStatus.SKIPPED, List.of());
        }
        if (schema == null || schema.isNull()) {
            return new Result(ParseStatus.VALID, null, fenced, parsed, SchemaStatus.NOT_APPLICABLE, List.of());
        }
        List<String> errors = validateAgainst(parsed, schema);
        return new Result(ParseStatus.VALID, null, fenced, parsed, errors.isEmpty() ? SchemaStatus.VALID : SchemaStatus.INVALID, errors);
    }

    public List<String> validateAgainst(JsonNode instance, JsonNode schema) {
        JsonSchema s;
        try {
            s = FACTORY.getSchema(schema);
        } catch (RuntimeException e) {
            return List.of("Schema could not be loaded: " + e.getMessage());
        }
        Set<ValidationMessage> msgs = s.validate(instance);
        return msgs.stream()
                .sorted(Comparator.comparing(v -> String.valueOf(v.getInstanceLocation())))
                .map(v -> v.getInstanceLocation() + ": " + v.getMessage().replaceFirst("^\\$[^:]*: ", ""))
                .toList();
    }

    /** Checks that a schema is a JSON object and is itself valid against the draft 2020-12 meta-schema. */
    public List<String> checkSchema(JsonNode schema) {
        if (schema == null || schema.isNull()) return List.of();
        if (!schema.isObject()) return List.of("Schema must be a JSON object");
        try {
            JsonSchema meta = FACTORY.getSchema(SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"));
            List<String> errors = meta.validate(schema).stream().map(ValidationMessage::getMessage).sorted().toList();
            if (!errors.isEmpty()) return errors;
            FACTORY.getSchema(schema); // must also compile
            return List.of();
        } catch (RuntimeException e) {
            return List.of("Schema could not be compiled: " + e.getMessage());
        }
    }

    public void requireValidSchema(JsonNode schema) {
        List<String> errors = checkSchema(schema);
        if (!errors.isEmpty()) throw ApiException.badRequest("INVALID_SCHEMA", "The output JSON Schema is not valid", errors);
    }

    public JsonNode parseStrict(String text) throws JsonProcessingException {
        try (var parser = STRICT.createParser(text)) {
            JsonNode node = STRICT.readTree(parser);
            if (node == null) throw new com.fasterxml.jackson.core.JsonParseException(parser, "No JSON content");
            if (parser.nextToken() != null) {
                throw new com.fasterxml.jackson.core.JsonParseException(parser, "Unexpected trailing content after the JSON document");
            }
            return node;
        } catch (JsonProcessingException e) {
            throw e;
        } catch (java.io.IOException e) {
            throw new com.fasterxml.jackson.core.JsonParseException(null, e.getMessage());
        }
    }
}
