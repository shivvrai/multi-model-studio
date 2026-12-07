package com.promptlab.prompts;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record PromptVariable(
        @NotBlank @Pattern(regexp = "^[A-Za-z_][A-Za-z0-9_]{0,63}$", message = "variable names use letters, digits and _") String name,
        String description,
        boolean required,
        String defaultValue) {}
