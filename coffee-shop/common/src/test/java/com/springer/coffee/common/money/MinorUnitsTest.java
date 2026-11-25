package com.springer.coffee.common.money;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MinorUnitsTest {

    @Test
    void addAndMultiplyUseExactIntegers() {
        assertThat(MinorUnits.multiply(450, 2, "cappuccino")).isEqualTo(900L);
        assertThat(MinorUnits.add(900, 350, "subtotal")).isEqualTo(1250L);
        assertThat(MinorUnits.subtractDiscount(1250, 100, "total")).isEqualTo(1150L);
    }

    @Test
    void negativeMoneyIsRejected() {
        assertThatThrownBy(() -> MinorUnits.requireNonNegative(-1, "price"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("price");
    }

    @Test
    void overflowFailsLoudly() {
        assertThatThrownBy(() -> MinorUnits.multiply(Long.MAX_VALUE, 2, "x"))
                .isInstanceOf(ArithmeticException.class)
                .hasMessageContaining("overflow");
    }

    @Test
    void discountGreaterThanSubtotalIsRejected() {
        assertThatThrownBy(() -> MinorUnits.subtractDiscount(100, 101, "total"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
