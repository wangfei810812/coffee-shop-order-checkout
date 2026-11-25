package com.springer.coffee.common.money;

/**
 * Integer minor-unit arithmetic helper (ADR-004, spec rule 1).
 *
 * <p>All amounts in this system are non-negative integer minor units. Floating point is
 * never used for money. The helpers here fail loudly on overflow and on negative input,
 * so a pricing bug cannot silently wrap into a wrong total.
 */
public final class MinorUnits {

    private MinorUnits() {
    }

    /** Rejects negative money; zero is valid. */
    public static long requireNonNegative(long amount, String field) {
        if (amount < 0) {
            throw new IllegalArgumentException(field + " must be >= 0, got " + amount);
        }
        return amount;
    }

    /** Adds two minor-unit amounts with overflow detection. */
    public static long add(long a, long b, String context) {
        requireNonNegative(a, context + ".a");
        requireNonNegative(b, context + ".b");
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw new ArithmeticException(context + " overflow: " + a + " + " + b);
        }
    }

    /** Multiplies a unit price by a quantity with overflow detection. */
    public static long multiply(long unitPrice, int quantity, String context) {
        requireNonNegative(unitPrice, context + ".unitPrice");
        if (quantity < 0) {
            throw new IllegalArgumentException(context + ".quantity must be >= 0, got " + quantity);
        }
        try {
            return Math.multiplyExact(unitPrice, quantity);
        } catch (ArithmeticException e) {
            throw new ArithmeticException(context + " overflow: " + unitPrice + " * " + quantity);
        }
    }

    /** Subtracts a discount from a subtotal, never producing a negative payable amount. */
    public static long subtractDiscount(long subtotal, long discount, String context) {
        requireNonNegative(subtotal, context + ".subtotal");
        requireNonNegative(discount, context + ".discount");
        if (discount > subtotal) {
            throw new IllegalArgumentException(
                    context + ": discount " + discount + " exceeds subtotal " + subtotal);
        }
        return subtotal - discount;
    }
}
