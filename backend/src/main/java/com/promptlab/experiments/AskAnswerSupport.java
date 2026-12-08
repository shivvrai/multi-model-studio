package com.promptlab.experiments;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.prompts.PromptVariable;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Consumer-safe formatting and sorting helpers for the Ask flow: extracts a confidence score (0..1) from JSON
 * outputs and orders answers so high-confidence succeeded runs come first and failed/timeout runs appear last.
 */
public final class AskAnswerSupport {
    private static final Pattern FENCE = Pattern.compile("^```(?:json|JSON)?\\s*\\n(.*?)\\n?```\\s*$", Pattern.DOTALL);

    private AskAnswerSupport() {}

    /**
     * Reads a top-level {@code confidence} / {@code confidence_score} / {@code confidenceScore} value from JSON
     * output (unwrapping a single markdown fence if present) and normalizes percentages {@code 1 < v <= 100} into 0..1.
     */
    public static Double extractConfidence(String responseText) {
        if (responseText == null || responseText.isBlank()) return null;
        String candidate = responseText.strip();
        Matcher m = FENCE.matcher(candidate);
        if (m.matches()) {
            candidate = m.group(1).strip();
        }
        JsonNode root;
        try {
            root = Jsons.MAPPER.readTree(candidate);
        } catch (Exception e) {
            return null;
        }
        if (root == null || !root.isObject()) return null;
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            if ("confidence".equalsIgnoreCase(key)
                    || "confidence_score".equalsIgnoreCase(key)
                    || "confidenceScore".equalsIgnoreCase(key)) {
                JsonNode val = entry.getValue();
                if (val == null || !val.isNumber()) return null;
                double d = val.asDouble();
                if (!Double.isFinite(d) || d < 0.0 || d > 100.0) return null;
                return d > 1.0 ? d / 100.0 : d;
            }
        }
        return null;
    }

    /**
     * Sorts Ask answer cards:
     * 1) SUCCEEDED with confidence (highest first, completion order tie-break)
     * 2) SUCCEEDED without confidence (completion order ascending)
     * 3) Active in-flight runs (PENDING / RUNNING)
     * 4) FAILED / TIMEOUT last
     */
    public static List<ExperimentService.RunView> sortRunsForAsk(List<ExperimentService.RunView> runs) {
        if (runs == null || runs.isEmpty()) return List.of();
        List<ExperimentService.RunView> copy = new ArrayList<>(runs);
        copy.sort((a, b) -> {
            int ga = groupRank(a);
            int gb = groupRank(b);
            if (ga != gb) return Integer.compare(ga, gb);
            if (ga == 0) {
                int cmp = Double.compare(b.confidence(), a.confidence());
                if (cmp != 0) return cmp;
            }
            int timeCmp = compareCompletedAt(a.completedAt(), b.completedAt());
            if (timeCmp != 0) return timeCmp;
            return Long.compare(a.id(), b.id());
        });
        return List.copyOf(copy);
    }

    private static int groupRank(ExperimentService.RunView r) {
        if ("SUCCEEDED".equals(r.status())) {
            return r.confidence() != null ? 0 : 1;
        }
        if ("FAILED".equals(r.status()) || "TIMEOUT".equals(r.status())) {
            return 3;
        }
        return 2;
    }

    private static int compareCompletedAt(Object a, Object b) {
        OffsetDateTime ta = asOffsetDateTime(a);
        OffsetDateTime tb = asOffsetDateTime(b);
        if (ta == null && tb == null) return 0;
        if (ta == null) return 1;
        if (tb == null) return -1;
        return ta.compareTo(tb);
    }

    private static OffsetDateTime asOffsetDateTime(Object v) {
        if (v instanceof OffsetDateTime odt) return odt;
        if (v instanceof String s && !s.isBlank()) {
            try { return OffsetDateTime.parse(s); } catch (Exception ignored) {}
        }
        return null;
    }

    /** Builds a human-readable summary of filled form values without exposing raw templates. */
    public static String buildQuestionSnapshot(String title, JsonNode variableValues, List<PromptVariable> declared) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isBlank()) sb.append(title.trim());
        if (variableValues != null && variableValues.isObject() && variableValues.size() > 0) {
            Map<String, String> labels = new LinkedHashMap<>();
            if (declared != null) {
                for (PromptVariable v : declared) labels.put(v.name(), v.effectiveLabel());
            }
            Iterator<Map.Entry<String, JsonNode>> it = variableValues.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String val = e.getValue().asText("").trim();
                if (val.isEmpty()) continue;
                String lbl = labels.getOrDefault(e.getKey(), PromptVariable.humanizeName(e.getKey()));
                String preview = val.length() > 300 ? val.substring(0, 297) + "..." : val;
                if (!sb.isEmpty()) sb.append("\n");
                sb.append(lbl).append(": ").append(preview);
            }
        }
        return sb.isEmpty() ? "(no inputs)" : sb.toString();
    }
}
