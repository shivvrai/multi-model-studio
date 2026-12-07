package com.promptlab.unit;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.evals.EvalGrader;
import com.promptlab.evals.EvalGrader.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Rule-based grading and the LLM-judge hook, without a database or a provider. */
class EvalGraderTest {
    static final String OUT = """
            {"customer_name": "Rahul Verma", "category": "High Value", "confidence": 0.82,
             "reasons": ["High balance", "Four products"], "flags": {"vip": true}}""";

    static EvalGrader.Outcome ok(String text, String schemaStatus) {
        JsonNode parsed;
        try { parsed = Jsons.MAPPER.readTree(text); } catch (Exception e) { parsed = null; }
        return new EvalGrader.Outcome(true, null, text, parsed, schemaStatus, 420, new BigDecimal("0.000135"));
    }

    static List<Status> statuses(EvalGrader.Grade g) { return g.checks().stream().map(EvalGrader.CheckResult::status).toList(); }

    @Test
    void validationNamesEachProblem() {
        JsonNode bad = Jsons.read("""
                [{"type": "nope"}, {"type": "field_equals"}, {"type": "regex", "pattern": "(["},
                 {"type": "field_in_range", "path": "x", "min": 5, "max": 1}, {"type": "llm_judge", "criteria": "ok", "minScore": 9},
                 {"type": "max_cost_usd", "value": -1}]""");
        List<String> problems = EvalGrader.validate(bad);
        assertThat(problems).hasSize(7);
        assertThat(String.join("\n", problems)).contains("unknown type", "path is required", "value is required", "invalid pattern",
                "min is greater than max", "minScore must be 1 to 5", "non-negative");
        assertThat(EvalGrader.validate(Jsons.read("""
                [{"type": "schema_valid"}, {"type": "field_equals", "path": "category", "value": "High Value"},
                 {"type": "llm_judge", "criteria": "Reasons cite the profile"}]"""))).isEmpty();
        assertThat(EvalGrader.validate(null)).isEmpty();
    }

    @Test
    void ruleChecksGradeTheOutput() {
        JsonNode checks = Jsons.read("""
                [{"type": "json_valid"}, {"type": "schema_valid"},
                 {"type": "field_equals", "path": "category", "value": "high value "},
                 {"type": "field_equals", "path": "flags.vip", "value": true},
                 {"type": "field_equals", "path": "reasons.1", "value": "Four products"},
                 {"type": "field_in_range", "path": "confidence", "min": 0.5, "max": 1},
                 {"type": "contains", "path": "customer_name", "value": "verma"},
                 {"type": "not_contains", "value": "Low Value"},
                 {"type": "regex", "path": "category", "pattern": "^(High|Medium) Value$"},
                 {"type": "max_latency_ms", "value": 1000}, {"type": "max_cost_usd", "value": 0.001}]""");
        EvalGrader.Grade g = EvalGrader.grade(checks, ok(OUT, "VALID"), null);
        assertThat(statuses(g)).containsOnly(Status.PASS);
        assertThat(g.passed()).isTrue();
        assertThat(g.score()).isEqualTo(1.0);
    }

    @Test
    void failuresAreExplainedAndScoredAsAShare() {
        JsonNode checks = Jsons.read("""
                [{"type": "schema_valid"}, {"type": "field_equals", "path": "category", "value": "Low Value"},
                 {"type": "field_in_range", "path": "confidence", "max": 0.5}, {"type": "field_equals", "path": "missing", "value": 1}]""");
        EvalGrader.Grade g = EvalGrader.grade(checks, ok(OUT, "VALID"), null);
        assertThat(statuses(g)).containsExactly(Status.PASS, Status.FAIL, Status.FAIL, Status.FAIL);
        assertThat(g.passed()).isFalse();
        assertThat(g.score()).isEqualTo(0.25);
        assertThat(g.checks().get(1).detail()).isEqualTo("Expected \"Low Value\", got \"High Value\"");
        assertThat(g.checks().get(3).detail()).contains("missing");
    }

    @Test
    void schemaCheckFollowsTheValidationStatus() {
        JsonNode checks = Jsons.read("[{\"type\": \"schema_valid\"}, {\"type\": \"json_valid\"}]");
        assertThat(statuses(EvalGrader.grade(checks, ok(OUT, "INVALID"), null))).containsExactly(Status.FAIL, Status.PASS);
        // no schema on the prompt: the check is skipped and does not count
        EvalGrader.Grade skipped = EvalGrader.grade(checks, ok(OUT, "NOT_APPLICABLE"), null);
        assertThat(statuses(skipped)).containsExactly(Status.SKIPPED, Status.PASS);
        assertThat(skipped.passed()).isTrue();
        // prose instead of JSON
        assertThat(statuses(EvalGrader.grade(checks, ok("Sure! Here you go", "SKIPPED"), null))).containsExactly(Status.FAIL, Status.FAIL);
    }

    @Test
    void aFailedModelCallFailsEveryCheck() {
        JsonNode checks = Jsons.read("[{\"type\": \"json_valid\"}, {\"type\": \"llm_judge\", \"criteria\": \"x\"}]");
        EvalGrader.Grade g = EvalGrader.grade(checks, new EvalGrader.Outcome(false, "rate limited", null, null, null, null, null),
                c -> { throw new AssertionError("the judge must not be called for a failed run"); });
        assertThat(statuses(g)).containsExactly(Status.FAIL, Status.FAIL);
        assertThat(g.score()).isZero();
        assertThat(g.checks().get(0).detail()).contains("rate limited");
    }

    @Test
    void judgeChecksUseTheJudgeAndItsThreshold() {
        JsonNode checks = Jsons.read("""
                [{"type": "llm_judge", "criteria": "Reasons are grounded"}, {"type": "llm_judge", "criteria": "Concise", "minScore": 2}]""");
        EvalGrader.Grade g = EvalGrader.grade(checks, ok(OUT, "VALID"),
                c -> c.startsWith("Reasons") ? new EvalGrader.JudgeVerdict(3, "One reason is vague.") : new EvalGrader.JudgeVerdict(5, "Short."));
        assertThat(statuses(g)).containsExactly(Status.FAIL, Status.PASS);
        assertThat(g.judgeScore()).isEqualTo(3);          // the lowest judge score is kept
        assertThat(g.judgeReason()).isEqualTo("One reason is vague.");
        assertThat(g.score()).isEqualTo(0.5);

        // no judge chosen: skipped, and it does not fail the case
        EvalGrader.Grade noJudge = EvalGrader.grade(checks, ok(OUT, "VALID"), null);
        assertThat(statuses(noJudge)).containsOnly(Status.SKIPPED);
        assertThat(noJudge.passed()).isTrue();

        // judge call errors are visible and fail the case
        EvalGrader.Grade broken = EvalGrader.grade(checks, ok(OUT, "VALID"), c -> { throw new IllegalStateException("timeout"); });
        assertThat(statuses(broken)).containsOnly(Status.ERROR);
        assertThat(broken.passed()).isFalse();
    }

    @Test
    void labelsAreReadable() {
        assertThat(EvalGrader.label(Jsons.read("{\"type\": \"field_equals\", \"path\": \"category\", \"value\": \"High Value\"}")))
                .isEqualTo("category = \"High Value\"");
        assertThat(EvalGrader.label(Jsons.read("{\"type\": \"field_in_range\", \"path\": \"confidence\", \"min\": 0, \"max\": 1}")))
                .isEqualTo("confidence in [0, 1]");
        assertThat(EvalGrader.label(Jsons.read("{\"type\": \"llm_judge\", \"criteria\": \"Grounded\"}"))).isEqualTo("Judge: Grounded (≥ 4/5)");
    }

    @Test
    void invalidOrOversizedArrayIndexIsTreatedAsMissingAndMultiLineJudgeWorks() {
        JsonNode checks = Jsons.read("""
                [{"type": "field_equals", "path": "reasons.99999999999999999999", "value": "x"},
                 {"type": "field_equals", "path": "reasons.99", "value": "x"},
                 {"type": "field_equals", "path": "reasons.nope", "value": "x"},
                 {"type": "llm_judge", "criteria": "Grounded"}]""");
        EvalGrader.Grade g = EvalGrader.grade(checks, ok(OUT, "VALID"),
                c -> new EvalGrader.JudgeVerdict(4, "Line one.\nLine two.\nLine three."));
        assertThat(statuses(g)).containsExactly(Status.FAIL, Status.FAIL, Status.FAIL, Status.PASS);
        assertThat(g.checks().get(0).detail()).contains("missing");
        assertThat(g.checks().get(1).detail()).contains("missing");
        assertThat(g.checks().get(2).detail()).contains("missing");
        assertThat(g.judgeScore()).isEqualTo(4);
        assertThat(g.judgeReason()).isEqualTo("Line one.\nLine two.\nLine three.");
    }
}
