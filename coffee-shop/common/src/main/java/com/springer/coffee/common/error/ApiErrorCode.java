package com.springer.coffee.common.error;

/**
 * Stable machine-readable error codes registered in docs/phase0/01-contract-matrix.md.
 * Code strings and status numbers are part of the public API contract.
 *
 * <p>Deliberately free of Spring types: the shared kernel must not depend on the web layer.
 */
public enum ApiErrorCode {

    VALIDATION_ERROR(400, "Malformed or unsupported request."),
    UNSUPPORTED_ITEM(422, "Item is not part of the catalogue."),
    ITEM_UNAVAILABLE(422, "Item is currently not sellable."),
    DUPLICATE_ORDER_LINE(422, "An item appears more than once in the cart."),
    ORDER_NOT_FOUND(404, "Order was not found."),
    UNAUTHORIZED(401, "Owner authentication required."),
    INSUFFICIENT_STOCK(409, "Requested quantity is not available."),
    IDEMPOTENCY_KEY_REUSED(409, "Key has already been used with a different request body."),
    ORDER_NOT_PAID(409, "Receipt is available only after confirmed payment."),
    INTERNAL_ERROR(500, "Unexpected server error.");

    private final int statusCode;
    private final String defaultMessage;

    ApiErrorCode(int statusCode, String defaultMessage) {
        this.statusCode = statusCode;
        this.defaultMessage = defaultMessage;
    }

    public int statusCode() {
        return statusCode;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public String code() {
        return name();
    }
}
