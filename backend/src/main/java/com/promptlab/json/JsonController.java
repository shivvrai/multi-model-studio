package com.promptlab.json;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/json")
@Tag(name = "JSON Schema validation")
public class JsonController {
    private final JsonValidationService service;

    public JsonController(JsonValidationService service) { this.service = service; }

    public record ValidateRequest(@NotNull String text, JsonNode schema) {}

    @PostMapping("/validate")
    public Map<String, Object> validate(@RequestBody ValidateRequest r) {
        List<String> schemaProblems = service.checkSchema(r.schema());
        Map<String, Object> out = new LinkedHashMap<>();
        if (!schemaProblems.isEmpty()) {
            out.put("schemaValid", false);
            out.put("schemaProblems", schemaProblems);
            return out;
        }
        JsonValidationService.Result res = service.validate(r.text(), r.schema());
        out.put("schemaValid", true);
        out.put("parseStatus", res.parseStatus());
        out.put("parseError", res.parseError());
        out.put("extractedFromCodeFence", res.extractedFromCodeFence());
        out.put("schemaValidationStatus", res.schemaStatus());
        out.put("schemaErrors", res.schemaErrors());
        return out;
    }

    @PostMapping("/check-schema")
    public Map<String, Object> checkSchema(@RequestBody JsonNode schema) {
        List<String> problems = service.checkSchema(schema);
        return Map.of("valid", problems.isEmpty(), "problems", problems);
    }
}
