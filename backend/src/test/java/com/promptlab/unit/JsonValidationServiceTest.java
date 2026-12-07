package com.promptlab.unit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promptlab.json.JsonValidationService;
import com.promptlab.json.JsonValidationService.ParseStatus;
import com.promptlab.json.JsonValidationService.SchemaStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JsonValidationServiceTest {
    final JsonValidationService svc = new JsonValidationService();
    final ObjectMapper om = new ObjectMapper();

    JsonNode schema() throws Exception {
        return om.readTree("""
                {"type":"object","required":["employee_name","gross_salary"],
                 "properties":{"employee_name":{"type":"string"},"gross_salary":{"type":"number","minimum":0}},
                 "additionalProperties":false}""");
    }

    @Test
    void reportsSyntaxErrorsSeparatelyFromSchema() throws Exception {
        var r = svc.validate("{\"employee_name\": \"Meera\", ", schema());
        assertThat(r.parseStatus()).isEqualTo(ParseStatus.INVALID);
        assertThat(r.parseError()).isNotBlank();
        assertThat(r.schemaStatus()).isEqualTo(SchemaStatus.SKIPPED);
    }

    @Test
    void rejectsProseAroundJsonAndTrailingContent() throws Exception {
        assertThat(svc.validate("Here you go: {\"a\":1}", null).parseStatus()).isEqualTo(ParseStatus.INVALID);
        assertThat(svc.validate("{\"a\":1} {\"b\":2}", null).parseStatus()).isEqualTo(ParseStatus.INVALID);
        assertThat(svc.validate("", null).parseStatus()).isEqualTo(ParseStatus.INVALID);
    }

    @Test
    void unwrapsASingleCodeFenceButSaysSo() throws Exception {
        var r = svc.validate("```json\n{\"employee_name\":\"Meera\",\"gross_salary\":10}\n```", schema());
        assertThat(r.parseStatus()).isEqualTo(ParseStatus.VALID);
        assertThat(r.extractedFromCodeFence()).isTrue();
        assertThat(r.schemaStatus()).isEqualTo(SchemaStatus.VALID);
    }

    @Test
    void validJsonCanStillFailTheSchema() throws Exception {
        var r = svc.validate("{\"employee_name\": 42, \"gross_salary\": -5, \"extra\": true}", schema());
        assertThat(r.parseStatus()).isEqualTo(ParseStatus.VALID);
        assertThat(r.schemaStatus()).isEqualTo(SchemaStatus.INVALID);
        assertThat(r.schemaErrors()).hasSizeGreaterThanOrEqualTo(3)
                .anyMatch(e -> e.contains("employee_name")).anyMatch(e -> e.contains("gross_salary")).anyMatch(e -> e.contains("extra"));
    }

    @Test
    void missingRequiredFieldIsReported() throws Exception {
        var r = svc.validate("{\"employee_name\":\"Meera\"}", schema());
        assertThat(r.schemaStatus()).isEqualTo(SchemaStatus.INVALID);
        assertThat(r.schemaErrors()).anyMatch(e -> e.contains("gross_salary"));
    }

    @Test
    void checksTheSchemaItself() throws Exception {
        assertThat(svc.checkSchema(schema())).isEmpty();
        assertThat(svc.checkSchema(om.readTree("{\"type\":\"objekt\"}"))).isNotEmpty();
        assertThat(svc.checkSchema(om.readTree("[1,2]"))).isNotEmpty();
    }
}
