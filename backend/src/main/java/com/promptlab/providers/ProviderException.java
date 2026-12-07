package com.promptlab.providers;

public class ProviderException extends RuntimeException {
    public enum Type { MISSING_CREDENTIALS, AUTHENTICATION, RATE_LIMIT, TIMEOUT, INVALID_REQUEST, REFUSAL, PROVIDER_ERROR,
        NETWORK, PROVIDER_DISABLED, UNSUPPORTED }

    private final Type type;
    private final Integer httpStatus;

    public ProviderException(Type type, String message) { this(type, message, null, null); }

    public ProviderException(Type type, String message, Integer httpStatus, Throwable cause) {
        super(message, cause);
        this.type = type;
        this.httpStatus = httpStatus;
    }

    public Type type() { return type; }
    public Integer httpStatus() { return httpStatus; }
}
