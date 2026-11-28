package com.springer.coffee.app.web.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Emits exactly one completion log line per HTTP request, after correlation id is in MDC
 * but before the controller advice has produced the final response status.
 *
 * <p>Deliberately excluded: query strings, headers (except the request id already in MDC),
 * request bodies and credentials. Including them would turn a debugging aid into a data leak.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        long start = System.nanoTime();
        String method = request.getMethod();
        String path = request.getRequestURI();
        try {
            chain.doFilter(request, response);
        } catch (Exception e) {
            log.error("http_request_exception method={} path={}", method, path, e);
            throw e;
        } finally {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            int status = response.getStatus();
            String outcome = status >= 500 ? "error" : status >= 400 ? "rejected" : "ok";
            String message = "http_request method={} path={} status={} durationMs={} outcome={}";
            if (status >= 500) {
                log.error(message, method, path, status, elapsedMs, outcome);
            } else if (status >= 400) {
                log.warn(message, method, path, status, elapsedMs, outcome);
            } else {
                log.info(message, method, path, status, elapsedMs, outcome);
            }
        }
    }
}
