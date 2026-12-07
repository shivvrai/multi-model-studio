package com.promptlab.prompts;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Minimal, safe {{variable}} substitution. No expressions, no code execution, no recursive expansion. */
public final class TemplateEngine {
    public static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_]{0,63})\\s*}}");
    public static final int MAX_VALUE_CHARS = 100_000;

    private TemplateEngine() {}

    public static LinkedHashSet<String> variablesIn(String... templates) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : templates) {
            if (t == null) continue;
            Matcher m = VAR.matcher(t);
            while (m.find()) out.add(m.group(1));
        }
        return out;
    }

    public record Resolution(String text, List<String> missing) {}

    /** Values are inserted literally; "{{" inside a value is not re-expanded because substitution is single-pass. */
    public static Resolution render(String template, Map<String, String> values, Set<String> optional) {
        List<String> missing = new ArrayList<>();
        Matcher m = VAR.matcher(template == null ? "" : template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String v = values == null ? null : values.get(name);
            if (v == null || v.isBlank()) {
                if (optional != null && optional.contains(name)) {
                    v = "";
                } else {
                    if (!missing.contains(name)) missing.add(name);
                    v = m.group(0);
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return new Resolution(sb.toString(), missing);
    }
}
