package com.promptlab.auth;

public enum Role {
    ADMIN, PROMPT_CREATOR, PROMPT_WRITER, CONSUMER, ANALYST;

    public String authority() { return "ROLE_" + name(); }
}
