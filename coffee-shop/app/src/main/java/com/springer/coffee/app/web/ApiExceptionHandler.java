package com.springer.coffee.app.web;

import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Central mapping from domain errors to the stable contract in phase0/01-contract-matrix.md.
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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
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
