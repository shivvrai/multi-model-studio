package com.promptlab.common;

import java.util.List;

public record PageResponse<T>(List<T> items, int page, int size, long total, int totalPages) {
    public static <T> PageResponse<T> of(List<T> items, int page, int size, long total) {
        int pages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
        return new PageResponse<>(items, page, size, total, pages);
    }

    public static int clampSize(Integer size) {
        if (size == null) return 20;
        return Math.max(1, Math.min(100, size));
    }

    public static int clampPage(Integer page) {
        return page == null ? 0 : Math.max(0, page);
    }
}
