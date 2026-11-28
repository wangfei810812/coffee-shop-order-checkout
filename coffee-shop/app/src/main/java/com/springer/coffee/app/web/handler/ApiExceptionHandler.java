package com.springer.coffee.app.web.handler;

import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Central mapping from domain errors to the stable contract in docs/phase0/01-contract-matrix.md.
 * Business failures never become 500; only truly unexpected exceptions do, and those are
 * logged without request bodies or credentials.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> handle(ApiException e) {
        // Expected business failures: record the stable code once, without a stack trace.
        // The request id comes from MDC, so this line joins the same trace as http_request.
        log.warn("api_rejected code={} status={} message={}",
                e.errorCode().code(), e.errorCode().statusCode(), e.getMessage());
        return response(e.errorCode().statusCode(), e.errorCode().code(), e.getMessage(), e.details());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class,
            IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> handleValidation(Exception e) {
        log.info("api_validation_failed type={}", e.getClass().getSimpleName());
        return response(400, ApiErrorCode.VALIDATION_ERROR.code(),
                ApiErrorCode.VALIDATION_ERROR.defaultMessage(), Map.of());
    }

    /**
     * A path variable that does not convert to its declared type is a malformed request, not a
     * server fault: {@code /api/v1/orders/not-a-uuid} is the client's mistake, and the conversion
     * failure is raised before any controller method runs. Only the parameter name and the type it
     * failed to become are logged — the raw value is client input.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handlePathTypeMismatch(
            MethodArgumentTypeMismatchException e) {
        Class<?> requiredType = e.getRequiredType();
        log.info("api_path_variable_mismatch variable={} requiredType={}",
                e.getName(), requiredType == null ? "unknown" : requiredType.getSimpleName());
        return response(400, ApiErrorCode.VALIDATION_ERROR.code(),
                ApiErrorCode.VALIDATION_ERROR.defaultMessage(), Map.of());
    }

    /**
     * Bean Validation failures raised by {@code @Valid @RequestBody} (and by {@code @Validated}
     * on method parameters). Only field paths are logged: rejected values may be customer data.
     * The response stays the contract's generic VALIDATION_ERROR envelope.
     */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class,
            ConstraintViolationException.class, HandlerMethodValidationException.class})
    public ResponseEntity<Map<String, Object>> handleConstraintViolation(Exception e) {
        log.info("api_validation_failed type={} fields={}", e.getClass().getSimpleName(), violatedFields(e));
        return response(400, ApiErrorCode.VALIDATION_ERROR.code(),
                ApiErrorCode.VALIDATION_ERROR.defaultMessage(), Map.of());
    }

    private static List<String> violatedFields(Exception e) {
        if (e instanceof BindException bind) {
            return bind.getBindingResult().getFieldErrors().stream()
                    .map(FieldError::getField).distinct().sorted().toList();
        }
        if (e instanceof ConstraintViolationException violations) {
            return violations.getConstraintViolations().stream()
                    .map(v -> v.getPropertyPath().toString()).distinct().sorted().toList();
        }
        return List.of();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        // Rejections the framework raises before any handler runs — unsupported media type,
        // unsupported method, unmapped path — are expected client errors, not server faults.
        // They carry their own status; the contract defines no dedicated code for them, so the
        // generic VALIDATION_ERROR ("Malformed or unsupported request.") is reused. Without
        // this branch the catch-all below turns 415/405 into 500 and logs a stack trace.
        if (e instanceof ErrorResponse rejected && rejected.getStatusCode().is4xxClientError()) {
            log.info("api_framework_rejected type={} status={}",
                    e.getClass().getSimpleName(), rejected.getStatusCode().value());
            return response(rejected.getStatusCode().value(), ApiErrorCode.VALIDATION_ERROR.code(),
                    ApiErrorCode.VALIDATION_ERROR.defaultMessage(), Map.of());
        }
        // Only truly unexpected failures carry a stack trace; bodies and headers are never logged.
        log.error("api_unexpected_error type={} message={}", e.getClass().getSimpleName(), e.getMessage(), e);
        return response(500, ApiErrorCode.INTERNAL_ERROR.code(),
                ApiErrorCode.INTERNAL_ERROR.defaultMessage(), Map.of());
    }

    private static ResponseEntity<Map<String, Object>> response(
            int status, String code, String message, Map<String, Object> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        if (!details.isEmpty()) {
            body.put("details", details);
        }
        return ResponseEntity.status(HttpStatus.valueOf(status)).body(body);
    }
}
