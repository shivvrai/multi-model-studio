package com.promptlab.prompts;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.List;
import java.util.Set;

/**
 * Variable metadata for prompt templates and Consumer input forms.
 * Supported {@code type} values: TEXT, LONG_TEXT, NUMBER, SELECT, DATE, BOOLEAN (defaults to TEXT).
 * Optional {@code factKey} maps an Ask form input directly to a user profile field in {@code finance_fields}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PromptVariable(
        @NotBlank @Pattern(regexp = "^[A-Za-z_][A-Za-z0-9_]{0,63}$", message = "variable names use letters, digits and _") String name,
        @JsonAlias("helpText") String description,
        boolean required,
        String defaultValue,
        String label,
        String type,
        List<String> options,
        String factKey) {

    public static final Set<String> VALID_TYPES = Set.of("TEXT", "LONG_TEXT", "NUMBER", "SELECT", "DATE", "BOOLEAN");

    public PromptVariable(String name, String description, boolean required, String defaultValue) {
        this(name, description, required, defaultValue, null, null, null, null);
    }

    public PromptVariable(String name, String description, boolean required, String defaultValue,
                          String label, String type, List<String> options) {
        this(name, description, required, defaultValue, label, type, options, null);
    }

    public String effectiveType() {
        if (type == null || type.isBlank()) return "TEXT";
        return type.trim().toUpperCase();
    }

    public String effectiveLabel() {
        if (label != null && !label.isBlank()) return label.trim();
        return humanizeName(name);
    }

    public static String humanizeName(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String clean = raw.trim().replace('_', ' ').replace('-', ' ').replaceAll("\\s+", " ");
        if (clean.isEmpty()) return "";
        return Character.toUpperCase(clean.charAt(0)) + clean.substring(1).toLowerCase();
    }
}
