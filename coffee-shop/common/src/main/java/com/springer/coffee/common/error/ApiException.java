package com.springer.coffee.common.error;

import java.util.LinkedHashMap;
import java.util.Map;

/** Domain-level exception carrying a stable error code. Mapped to HTTP in the app adapter (Phase 4). */
public class ApiException extends RuntimeException {

    private final ApiErrorCode errorCode;
    private final Map<String, Object> details;

    public ApiException(ApiErrorCode errorCode, String message) {
        this(errorCode, message, Map.of());
    }

    public ApiException(ApiErrorCode errorCode, String message, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.details = new LinkedHashMap<>(details);
    }

    public ApiErrorCode errorCode() {
        return errorCode;
    }

    public Map<String, Object> details() {
        return Map.copyOf(details);
    }

    public static ApiException validation(String message) {
        return new ApiException(ApiErrorCode.VALIDATION_ERROR, message);
    }

    public static ApiException insufficientStock(String message) {
        return new ApiException(ApiErrorCode.INSUFFICIENT_STOCK, message);
    }

    public static ApiException idempotencyReused() {
        return new ApiException(
                ApiErrorCode.IDEMPOTENCY_KEY_REUSED,
                "Key has already been used with a different request body.");
    }
}
