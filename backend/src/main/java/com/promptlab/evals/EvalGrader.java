package com.promptlab.evals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Deterministic grading of one model output against a test case's checks. Pure logic: the LLM judge is passed in,
 * so everything here is unit-testable without a database or a provider.
 *
 * <p>Check types (stored as JSON objects in {@code eval_cases.checks}):
 * <ul>
 *   <li>{@code json_valid}: the output parses as JSON</li>
 *   <li>{@code schema_valid}: the output matches the prompt's JSON Schema</li>
 *   <li>{@code field_equals} {path, value}: a JSON field equals a value (strings compared trimmed, case-insensitive)</li>
 *   <li>{@code field_in_range} {path, min?, max?}: a numeric JSON field lies within bounds</li>
 *   <li>{@code contains} / {@code not_contains} {value, path?, caseSensitive?}: text (or a field) contains / lacks a substring</li>
 *   <li>{@code regex} {pattern, path?}: text (or a field) matches a regular expression</li>
 *   <li>{@code max_latency_ms} {value} and {@code max_cost_usd} {value}: performance budgets</li>
 *   <li>{@code llm_judge} {criteria, minScore?}: a judge model scores the output 1-5 against the criteria (default pass: 4)</li>
 * </ul>
 */
public final class EvalGrader {

    public static final Set<String> TYPES = Set.of("json_valid", "schema_valid", "field_equals", "field_in_range", "contains",
            "not_contains", "regex", "max_latency_ms", "max_cost_usd", "llm_judge");

    public enum Status { PASS, FAIL, SKIPPED, ERROR }

    public record CheckResult(String type, String label, Status status, String detail) {}

    /** What the model run produced. {@code parsedJson} is null when the output is not valid JSON. */
    public record Outcome(boolean succeeded, String errorMessage, String text, JsonNode parsedJson, String schemaStatus,
                          Integer latencyMs, BigDecimal costUsd) {}

    public record JudgeVerdict(int score, String reason) {}

    /** Calls the judge model; returns null when no judge model was chosen for the run. May throw on provider errors. */
    @FunctionalInterface
    public interface Judge {
        JudgeVerdict judge(String criteria);
    }

    public record Grade(boolean passed, double score, List<CheckResult> checks, Integer judgeScore, String judgeReason) {}

    private EvalGrader() {}

    // ------------------------------------------------------------------ validation (when a case is saved)

    /** Returns human-readable problems; empty means the checks are usable. */
    public static List<String> validate(JsonNode checks) {
        List<String> problems = new ArrayList<>();
        if (checks == null || checks.isNull()) return problems;
        if (!checks.isArray()) { problems.add("checks must be a list"); return problems; }
        if (checks.size() > 20) problems.add("At most 20 checks per test case");
        int i = 0;
        for (JsonNode c : checks) {
            i++;
            String type = c.path("type").asText("");
            String where = "Check " + i + " (" + (type.isEmpty() ? "no type" : type) + "): ";
            if (!TYPES.contains(type)) { problems.add(where + "unknown type; use one of " + String.join(", ", TYPES.stream().sorted().toList())); continue; }
            switch (type) {
                case "field_equals" -> {
                    if (blank(c, "path")) problems.add(where + "path is required (for example \"category\")");
                    if (!c.has("value")) problems.add(where + "value is required");
                }
                case "field_in_range" -> {
                    if (blank(c, "path")) problems.add(where + "path is required");
                    if (!c.path("min").isNumber() && !c.path("max").isNumber()) problems.add(where + "set min, max or both (numbers)");
                    if (c.path("min").isNumber() && c.path("max").isNumber() && c.path("min").asDouble() > c.path("max").asDouble())
                        problems.add(where + "min is greater than max");
                }
                case "contains", "not_contains" -> { if (blank(c, "value")) problems.add(where + "value is required"); }
                case "regex" -> {
                    if (blank(c, "pattern")) problems.add(where + "pattern is required");
                    else try { Pattern.compile(c.path("pattern").asText()); } catch (PatternSyntaxException e) { problems.add(where + "invalid pattern: " + e.getDescription()); }
                }
                case "max_latency_ms", "max_cost_usd" -> {
                    if (!c.path("value").isNumber() || c.path("value").asDouble() < 0) problems.add(where + "value must be a non-negative number");
                }
                case "llm_judge" -> {
                    if (blank(c, "criteria")) problems.add(where + "criteria is required (what a good answer must do)");
                    if (c.has("minScore") && (!c.path("minScore").canConvertToInt() || c.path("minScore").asInt() < 1 || c.path("minScore").asInt() > 5))
                        problems.add(where + "minScore must be 1 to 5");
                }
                default -> { }
            }
        }
        return problems;
    }

    // ------------------------------------------------------------------ grading

    public static Grade grade(JsonNode checks, Outcome o, Judge judge) {
        List<CheckResult> results = new ArrayList<>();
        Integer judgeScore = null;
        String judgeReason = null;
        if (!o.succeeded()) {
            String why = "The model call failed: " + (o.errorMessage() == null ? "no output" : o.errorMessage());
            if (checks == null || checks.isEmpty()) results.add(new CheckResult("run", "Model call", Status.FAIL, why));
            else for (JsonNode c : checks) results.add(new CheckResult(c.path("type").asText(), label(c), Status.FAIL, why));
            return new Grade(false, 0, results, null, null);
        }
        if (checks != null) {
            for (JsonNode c : checks) {
                String type = c.path("type").asText();
                if (type.equals("llm_judge")) {
                    Judged j = judgeCheck(c, judge);
                    results.add(j.result());
                    if (j.verdict() != null && (j.result().status() == Status.PASS || j.result().status() == Status.FAIL)) {
                        // keep the judge's score/reason for the lowest-scoring judge check (the most informative one)
                        int s = j.verdict().score();
                        if (judgeScore == null || s < judgeScore) {
                            judgeScore = s;
                            judgeReason = j.verdict().reason() == null ? "" : j.verdict().reason().trim();
                        }
                    }
                } else {
                    results.add(check(c, o));
                }
            }
        }
        long graded = results.stream().filter(r -> r.status() == Status.PASS || r.status() == Status.FAIL).count();
        long passedCount = results.stream().filter(r -> r.status() == Status.PASS).count();
        boolean anyBad = results.stream().anyMatch(r -> r.status() == Status.FAIL || r.status() == Status.ERROR);
        double score = graded == 0 ? 1.0 : (double) passedCount / graded;
        return new Grade(!anyBad, Math.round(score * 10000) / 10000.0, results, judgeScore, judgeReason);
    }

    private record Judged(CheckResult result, JudgeVerdict verdict) {}

    private static Judged judgeCheck(JsonNode c, Judge judge) {
        int min = c.path("minScore").asInt(4);
        String criteria = c.path("criteria").asText();
        JudgeVerdict v;
        try {
            v = judge == null ? null : judge.judge(criteria);
        } catch (RuntimeException e) {
            return new Judged(new CheckResult("llm_judge", label(c), Status.ERROR, "Judge call failed: " + e.getMessage()), null);
        }
        if (v == null) return new Judged(new CheckResult("llm_judge", label(c), Status.SKIPPED, "No judge model was selected for this run"), null);
        String detail = "Score " + v.score() + "/5. " + (v.reason() == null ? "" : v.reason());
        return new Judged(new CheckResult("llm_judge", label(c), v.score() >= min ? Status.PASS : Status.FAIL, detail.trim()), v);
    }

    static CheckResult check(JsonNode c, Outcome o) {
        String type = c.path("type").asText();
        String label = label(c);
        return switch (type) {
            case "json_valid" -> o.parsedJson() != null ? pass(type, label, "Output is valid JSON")
                    : fail(type, label, "Output is not valid JSON");
            case "schema_valid" -> switch (o.schemaStatus() == null ? "" : o.schemaStatus()) {
                case "VALID" -> pass(type, label, "Output matches the JSON Schema");
                case "INVALID" -> fail(type, label, "Output does not match the JSON Schema");
                case "NOT_APPLICABLE" -> new CheckResult(type, label, Status.SKIPPED, "The prompt has no JSON Schema");
                default -> fail(type, label, "Schema validation was not possible (the output is not valid JSON)");
            };
            case "field_equals" -> {
                JsonNode actual = field(o.parsedJson(), c.path("path").asText());
                JsonNode expected = c.path("value");
                if (actual == null) yield fail(type, label, "Field '" + c.path("path").asText() + "' is missing");
                yield equalsLoosely(actual, expected) ? pass(type, label, "Got " + show(actual))
                        : fail(type, label, "Expected " + show(expected) + ", got " + show(actual));
            }
            case "field_in_range" -> {
                JsonNode actual = field(o.parsedJson(), c.path("path").asText());
                if (actual == null) yield fail(type, label, "Field '" + c.path("path").asText() + "' is missing");
                if (!actual.isNumber()) yield fail(type, label, "Field is not a number: " + show(actual));
                double v = actual.asDouble();
                boolean ok = (!c.path("min").isNumber() || v >= c.path("min").asDouble()) && (!c.path("max").isNumber() || v <= c.path("max").asDouble());
                yield ok ? pass(type, label, "Got " + show(actual)) : fail(type, label, "Got " + show(actual) + ", outside the range");
            }
            case "contains", "not_contains" -> {
                String hay = target(c, o);
                if (hay == null) yield fail(type, label, "Field '" + c.path("path").asText() + "' is missing");
                boolean cs = c.path("caseSensitive").asBoolean(false);
                String needle = c.path("value").asText();
                boolean found = cs ? hay.contains(needle) : hay.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
                boolean ok = type.equals("contains") == found;
                yield ok ? pass(type, label, (found ? "Found" : "Did not find") + " \"" + needle + "\"")
                        : fail(type, label, (found ? "Found" : "Did not find") + " \"" + needle + "\"");
            }
            case "regex" -> {
                String hay = target(c, o);
                if (hay == null) yield fail(type, label, "Field '" + c.path("path").asText() + "' is missing");
                boolean ok = Pattern.compile(c.path("pattern").asText()).matcher(hay).find();
                yield ok ? pass(type, label, "Pattern matched") : fail(type, label, "Pattern did not match");
            }
            case "max_latency_ms" -> {
                if (o.latencyMs() == null) yield new CheckResult(type, label, Status.SKIPPED, "Latency was not recorded");
                yield o.latencyMs() <= c.path("value").asDouble() ? pass(type, label, o.latencyMs() + " ms")
                        : fail(type, label, o.latencyMs() + " ms is over the budget");
            }
            case "max_cost_usd" -> {
                if (o.costUsd() == null) yield new CheckResult(type, label, Status.SKIPPED, "Cost was not recorded");
                yield o.costUsd().doubleValue() <= c.path("value").asDouble() ? pass(type, label, "$" + o.costUsd().stripTrailingZeros().toPlainString())
                        : fail(type, label, "$" + o.costUsd().stripTrailingZeros().toPlainString() + " is over the budget");
            }
            default -> new CheckResult(type, label, Status.ERROR, "Unknown check type");
        };
    }

    /** A short human label, e.g. {@code category = "High Value"}. */
    public static String label(JsonNode c) {
        String type = c.path("type").asText();
        String path = c.path("path").asText("");
        return switch (type) {
            case "json_valid" -> "Valid JSON";
            case "schema_valid" -> "Matches schema";
            case "field_equals" -> path + " = " + show(c.path("value"));
            case "field_in_range" -> path + " in [" + (c.path("min").isNumber() ? c.path("min").asText() : "…") + ", "
                    + (c.path("max").isNumber() ? c.path("max").asText() : "…") + "]";
            case "contains" -> (path.isEmpty() ? "Output" : path) + " contains \"" + c.path("value").asText() + "\"";
            case "not_contains" -> (path.isEmpty() ? "Output" : path) + " does not contain \"" + c.path("value").asText() + "\"";
            case "regex" -> (path.isEmpty() ? "Output" : path) + " matches /" + c.path("pattern").asText() + "/";
            case "max_latency_ms" -> "Latency ≤ " + c.path("value").asText() + " ms";
            case "max_cost_usd" -> "Cost ≤ $" + c.path("value").asText();
            case "llm_judge" -> "Judge: " + truncate(c.path("criteria").asText(), 80) + " (≥ " + c.path("minScore").asInt(4) + "/5)";
            default -> type;
        };
    }

    /** Resolves "a.b.0.c" in a JSON document; null when absent. */
    public static JsonNode field(JsonNode root, String path) {
        if (root == null || path == null || path.isBlank()) return null;
        JsonNode cur = root;
        for (String part : path.split("\\.")) {
            if (cur == null) return null;
            if (cur.isArray() && part.matches("\\d+")) {
                int idx;
                try {
                    idx = Integer.parseInt(part);
                } catch (NumberFormatException e) {
                    return null;
                }
                if (idx < 0 || idx >= cur.size()) return null;
                cur = cur.get(idx);
            }
            else if (cur.isObject()) cur = cur.get(part);
            else return null;
        }
        return cur == null || cur.isMissingNode() ? null : cur;
    }

    static boolean equalsLoosely(JsonNode actual, JsonNode expected) {
        if (actual.isNumber() && expected.isNumber()) return Math.abs(actual.asDouble() - expected.asDouble()) < 1e-9;
        if (actual.isTextual() && expected.isTextual())
            return actual.asText().trim().equalsIgnoreCase(expected.asText().trim());
        if (actual.isNumber() && expected.isTextual()) {
            try { return Math.abs(actual.asDouble() - Double.parseDouble(expected.asText().trim())) < 1e-9; } catch (NumberFormatException e) { return false; }
        }
        if (actual.isBoolean() && expected.isTextual()) return actual.asText().equalsIgnoreCase(expected.asText().trim());
        return actual.equals(expected);
    }

    private static String target(JsonNode c, Outcome o) {
        String path = c.path("path").asText("");
        if (path.isEmpty()) return o.text() == null ? "" : o.text();
        JsonNode f = field(o.parsedJson(), path);
        return f == null ? null : (f.isTextual() ? f.asText() : f.toString());
    }

    private static boolean blank(JsonNode c, String key) { return !c.hasNonNull(key) || c.path(key).asText().isBlank(); }

    private static String show(JsonNode n) { return n == null ? "nothing" : truncate(n.isTextual() ? "\"" + n.asText() + "\"" : n.toString(), 120); }

    private static String truncate(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    private static CheckResult pass(String t, String l, String d) { return new CheckResult(t, l, Status.PASS, d); }

    private static CheckResult fail(String t, String l, String d) { return new CheckResult(t, l, Status.FAIL, d); }

    public static ArrayNode toJson(List<CheckResult> results) {
        ArrayNode a = Jsons.MAPPER.createArrayNode();
        for (CheckResult r : results) {
            ObjectNode o = a.addObject();
            o.put("type", r.type());
            o.put("label", r.label());
            o.put("status", r.status().name());
            o.put("detail", r.detail());
        }
        return a;
    }
}
