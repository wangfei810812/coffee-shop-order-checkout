package com.springer.coffee.app.web;

import com.springer.coffee.common.error.ApiException;

import java.util.UUID;

/**
 * Parses the {@code {orderId}} path variable for the three endpoints that take an order id.
 *
 * <p>Extracted rather than duplicated: an unparsable id is a client mistake and must map to
 * the contract's {@code 400 VALIDATION_ERROR} on every endpoint, so the mapping belongs in one
 * place instead of being re-derived from {@link UUID#fromString} in each controller.
 */
final class OrderIds {

    private OrderIds() {}

    static UUID parse(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
    }
}
