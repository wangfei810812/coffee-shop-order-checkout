package com.springer.coffee.orders.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Order aggregate root. All amounts are integer minor units frozen at creation. */
public record Order(
        UUID id,
        String orderNumber,
        String customerName,
        OrderStatus status,
        String currency,
        List<PricingEngine.PricedLine> lines,
        long subtotalMinor,
        long discountMinor,
        long totalMinor,
        int version,
        Instant createdAt,
        Instant paidAt) {

    public Order {
        lines = List.copyOf(lines);
    }

    public boolean isPaid() {
        return status.isPaid();
    }

    /** Returns a new instance representing the single allowed transition to PAID. */
    public Order markPaid(Instant paidAt) {
        if (status.isPaid()) {
            throw new IllegalStateException("Cannot transition PAID order");
        }
        if (paidAt == null) {
            throw new IllegalArgumentException("paidAt required");
        }
        return new Order(id, orderNumber, customerName, OrderStatus.PAID, currency,
                lines, subtotalMinor, discountMinor, totalMinor, version + 1, createdAt, paidAt);
    }
}
