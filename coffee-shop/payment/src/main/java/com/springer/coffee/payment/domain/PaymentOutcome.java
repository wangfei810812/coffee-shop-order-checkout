package com.springer.coffee.payment.domain;

/** Client-declared deterministic outcome of the mock provider. */
public enum PaymentOutcome {
    APPROVE,
    DECLINE;

    public boolean isApprove() {
        return this == APPROVE;
    }
}
