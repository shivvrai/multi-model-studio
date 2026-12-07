package com.promptlab.common;

import java.time.Instant;
import java.util.List;

public record ApiError(int status, String code, String message, List<String> details, String path, Instant timestamp) {}
