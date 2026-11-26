package com.springer.coffee.common.logging;

import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Small, dependency-light helper for adding removable fields to the logging context.
 *
 * <p>Why it exists: MDC is thread-local, so a value put by a service must be removed on
 * every exit path (including exceptions). A try-with-resources scope makes that boundary
 * explicit and prevents one request's order id leaking into the next request's log lines.
 *
 * <p>Values are sanitised before entering MDC: log injectors often try CRLF or control
 * characters in headers and keys, and printing those would corrupt file/console output.
 */
public final class MdcContext implements AutoCloseable {

    private static final int MAX_VALUE_LENGTH = 128;

    private final Map<String, String> previous = new HashMap<>();

    private MdcContext() {}

    public static MdcContext of() {
        return new MdcContext();
    }

    /** Adds/replaces one MDC field. Passing {@code null} removes the field. */
    public MdcContext put(String key, String value) {
        Objects.requireNonNull(key, "key must not be null");
        previous.putIfAbsent(key, MDC.get(key));
        String sanitized = sanitize(value);
        if (sanitized == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, sanitized);
        }
        return this;
    }

    @Override
    public void close() {
        previous.forEach((key, value) -> {
            if (value == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, value);
            }
        });
        previous.clear();
    }

    /** Replaces anything outside a conservative token alphabet and caps the length. */
    public static String sanitize(String value) {
        if (value == null) {
            return null;
        }
        String compact = value.replaceAll("[^A-Za-z0-9._:-]", "_");
        return compact.length() > MAX_VALUE_LENGTH ? compact.substring(0, MAX_VALUE_LENGTH) : compact;
    }
}
