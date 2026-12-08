package com.promptlab.finance;

import com.promptlab.memory.MemorySafetyFilter;

/** Thin compatibility wrapper delegating to {@link MemorySafetyFilter}. */
public final class FinanceSafetyFilter {
    private FinanceSafetyFilter() {}

    public static boolean containsSecret(String text) {
        return MemorySafetyFilter.containsSecret(text);
    }

    public static String maskSensitiveIds(String text) {
        return MemorySafetyFilter.maskSensitiveIds(text);
    }
}
