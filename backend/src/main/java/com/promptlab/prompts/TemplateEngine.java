package com.promptlab.prompts;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Minimal, safe {{variable}} and {{profile.<field_key>}} substitution. No expressions, no code execution, no recursive expansion. */
public final class TemplateEngine {
    public static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_]{0,63})\\s*}}");
    public static final Pattern PROFILE_VAR = Pattern.compile("\\{\\{\\s*profile\\.([a-z][a-z0-9_.]{0,79})\\s*}}");
    private static final Pattern ANY_VAR = Pattern.compile("\\{\\{\\s*(?:profile\\.([a-z][a-z0-9_.]{0,79})|([A-Za-z_][A-Za-z0-9_]{0,63}))\\s*}}");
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

    public static LinkedHashSet<String> profileKeysIn(String... templates) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : templates) {
            if (t == null) continue;
            Matcher m = PROFILE_VAR.matcher(t);
            while (m.find()) out.add(m.group(1));
        }
        return out;
    }

    public record Resolution(String text, List<String> missing) {}

    /** Values are inserted literally; "{{" inside a value is not re-expanded because substitution is single-pass. */
    public static Resolution render(String template, Map<String, String> values, Set<String> optional) {
        return render(template, values, optional, Map.of());
    }

    public static Resolution render(String template, Map<String, String> values, Set<String> optional,
                                    Map<String, String> profileValues) {
        List<String> missing = new ArrayList<>();
        Matcher m = ANY_VAR.matcher(template == null ? "" : template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String profileKey = m.group(1);
            String varName = m.group(2);
            String v;
            String missingName;
            if (profileKey != null) {
                v = profileValues == null ? null : profileValues.get(profileKey);
                if ((v == null || v.isBlank()) && values != null) {
                    v = values.get("profile." + profileKey);
                }
                missingName = "profile." + profileKey;
            } else {
                v = values == null ? null : values.get(varName);
                missingName = varName;
            }
            if (v == null || v.isBlank()) {
                if (optional != null && optional.contains(missingName)) {
                    v = "";
                } else {
                    if (!missing.contains(missingName)) missing.add(missingName);
                    v = m.group(0);
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return new Resolution(sb.toString(), missing);
    }
}
