package com.springer.coffee.payment.domain;

import com.springer.coffee.orders.domain.OrderStatus;

/**
 * Pure decision logic for the payment state machine (docs/phase0/03, transitions T2-T6).
 *
 * <p>The crucial property: once PAID, every subsequent attempt — APPROVE or DECLINE,
 * same or different idempotency key — resolves to a no-op replay of APPROVED.
 * There is no PAID -> PENDING_PAYMENT edge.
 */
public final class PaymentStateMachine {

    private PaymentStateMachine() {
    }

    public record Decision(boolean shouldTransition, boolean stockCheckRequired, String replayOutcome) {}

    public static Decision decide(OrderStatus current, PaymentOutcome requested) {
        if (current == OrderStatus.PAID) {
            // T4/T5: absorbing state; return APPROVED regardless of the late request.
            return new Decision(false, false, "APPROVED");
        }
        if (requested == PaymentOutcome.DECLINE) {
            // T3: non-destructive, no stock touch.
            return new Decision(false, false, "DECLINED");
        }
        // T2: attempt approval; stock must be re-checked inside the transaction.
        return new Decision(true, true, null);
    }
}
