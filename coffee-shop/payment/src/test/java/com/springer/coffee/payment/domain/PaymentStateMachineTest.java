package com.springer.coffee.payment.domain;

import com.springer.coffee.orders.domain.OrderStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentStateMachineTest {

    @Test
    void pendingApproveRequiresStockCheckAndTransition() {
        PaymentStateMachine.Decision d =
                PaymentStateMachine.decide(OrderStatus.PENDING_PAYMENT, PaymentOutcome.APPROVE);
        assertThat(d.shouldTransition()).isTrue();
        assertThat(d.stockCheckRequired()).isTrue();
        assertThat(d.replayOutcome()).isNull();
    }

    @Test
    void pendingDeclineIsNonDestructive() {
        PaymentStateMachine.Decision d =
                PaymentStateMachine.decide(OrderStatus.PENDING_PAYMENT, PaymentOutcome.DECLINE);
        assertThat(d.shouldTransition()).isFalse();
        assertThat(d.stockCheckRequired()).isFalse();
        assertThat(d.replayOutcome()).isEqualTo("DECLINED");
    }

    @Test
    void paidApproveIsNoOpReplay() {
        PaymentStateMachine.Decision d =
                PaymentStateMachine.decide(OrderStatus.PAID, PaymentOutcome.APPROVE);
        assertThat(d.shouldTransition()).isFalse();
        assertThat(d.stockCheckRequired()).isFalse();
        assertThat(d.replayOutcome()).isEqualTo("APPROVED");
    }

    @Test
    void lateDeclineAfterPaidNeverRollsBack() {
        PaymentStateMachine.Decision d =
                PaymentStateMachine.decide(OrderStatus.PAID, PaymentOutcome.DECLINE);
        assertThat(d.shouldTransition()).isFalse();
        assertThat(d.stockCheckRequired()).isFalse();
        assertThat(d.replayOutcome()).isEqualTo("APPROVED");
    }
}
