package com.promptlab.providers;

/** Provider-neutral chat turn. role is "user" or "assistant"; system text travels separately. */
public record ChatMessage(String role, String content) {
    public static ChatMessage user(String c) { return new ChatMessage("user", c); }
    public static ChatMessage assistant(String c) { return new ChatMessage("assistant", c); }
}
