package com.springer.coffee.common.idempotency;

import java.util.Set;

/**
 * Whitelist of JSON paths that participate in the semantic idempotency hash.
 *
 * <p>Paths are dot-separated. For an array the path denotes every element of that
 * array, so {@code items.quantity} applies to {@code items[0].quantity},
 * {@code items[1].quantity} and so on. A path that is a prefix of another allowed
 * path is retained as a container: {@code items} is kept because
 * {@code items.itemId} is allowed. Everything else is an undeclared field and is
 * excluded from the hash (phase0/05 step 5).
 *
 * <p>{@link #ALL} disables filtering and exists only for canonicalization
 * normalization tests. Production endpoints must pass the exact paths declared
 * by their OpenAPI request schema.
 */
public record CanonicalizationSchema(Set<String> allowedPaths) {

    /** No filtering — for tests that exercise normalization rules in isolation. */
    public static final CanonicalizationSchema ALL = new CanonicalizationSchema(null);

    /** Whitelist built from the schema's declared field paths. */
    public static CanonicalizationSchema of(String... paths) {
        return new CanonicalizationSchema(Set.of(paths));
    }

    /** Whether {@code path} is declared, or is a container leading to a declared path. */
    public boolean allows(String path) {
        if (allowedPaths == null) {
            return true;
        }
        return allowedPaths.contains(path)
                || allowedPaths.stream().anyMatch(allowed -> allowed.startsWith(path + "."));
    }
}
