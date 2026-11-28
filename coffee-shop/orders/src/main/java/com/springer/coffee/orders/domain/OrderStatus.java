package com.springer.coffee.orders.domain;

/** Two-state machine from docs/phase0/03-state-machine.md. PAID is absorbing. */
public enum OrderStatus {
    PENDING_PAYMENT,
    PAID;

    public boolean isPaid() {
        return this == PAID;
    }
}
