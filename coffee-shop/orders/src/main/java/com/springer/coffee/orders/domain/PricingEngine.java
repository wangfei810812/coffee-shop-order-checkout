package com.springer.coffee.orders.domain;

import com.springer.coffee.catalog.domain.ComboOffer;
import com.springer.coffee.catalog.domain.MenuItem;
import com.springer.coffee.common.money.MinorUnits;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server-authoritative pricing as a pure function (ADR-004, spec rules 1-3).
 *
 * <p>Input: requested lines + a catalogue snapshot. Output: per-line totals and a
 * price breakdown. No I/O, no clock, no randomness — trivially unit-testable.
 *
 * <p>Discount rule: for each active offer, eligible = min(qtyA, qtyB), and each
 * eligible pair saves (priceA + priceB - bundlePrice). Seed data has exactly one
 * non-overlapping offer. Overlapping offers are rejected explicitly rather than
 * silently double-discounting a unit (phase0 U-04).
 */
public final class PricingEngine {

    private PricingEngine() {
    }

    public record LineInput(String itemId, int quantity) {}

    public record PricedLine(
            String itemId,
            String nameSnapshot,
            long unitPriceMinor,
            int quantity,
            long lineTotalMinor) {}

    public record Breakdown(
            List<PricedLine> lines,
            long subtotalMinor,
            long discountMinor,
            long totalMinor,
            String currency) {}

    public static Breakdown price(
            List<LineInput> requested,
            Map<String, MenuItem> catalogue,
            List<ComboOffer> activeOffers) {

        if (requested == null || requested.isEmpty()) {
            throw new IllegalArgumentException("Cart must contain at least one line");
        }

        Set<String> seen = new HashSet<>();
        Map<String, Integer> quantities = new LinkedHashMap<>();
        List<PricedLine> lines = new ArrayList<>();
        long subtotal = 0;
        String currency = null;

        for (LineInput line : requested) {
            if (line.itemId() == null || line.itemId().isBlank()) {
                throw new IllegalArgumentException("itemId required");
            }
            if (!seen.add(line.itemId())) {
                throw new DuplicateLineException(line.itemId());
            }
            if (line.quantity() < 1 || line.quantity() > 20) {
                throw new IllegalArgumentException(
                        "quantity for " + line.itemId() + " must be 1..20, got " + line.quantity());
            }
            MenuItem item = catalogue.get(line.itemId());
            if (item == null) {
                throw new UnknownItemException(line.itemId());
            }
            if (!item.available()) {
                throw new UnavailableItemException(line.itemId());
            }
            if (currency == null) {
                currency = item.currency();
            } else if (!currency.equals(item.currency())) {
                throw new IllegalArgumentException("Mixed currencies are not supported");
            }
            long lineTotal = MinorUnits.multiply(item.priceMinor(), line.quantity(), "lineTotal");
            lines.add(new PricedLine(
                    item.id(), item.name(), item.priceMinor(), line.quantity(), lineTotal));
            subtotal = MinorUnits.add(subtotal, lineTotal, "subtotal");
            quantities.put(line.itemId(), line.quantity());
        }

        long discount = computeDiscount(quantities, catalogue, activeOffers);
        long total = MinorUnits.subtractDiscount(subtotal, discount, "total");
        return new Breakdown(List.copyOf(lines), subtotal, discount, total, currency);
    }

    private static long computeDiscount(
            Map<String, Integer> quantities,
            Map<String, MenuItem> catalogue,
            List<ComboOffer> offers) {

        if (offers == null || offers.isEmpty()) {
            return 0;
        }

        // Reject overlapping offers: each item unit may be discounted at most once.
        Map<String, Integer> usage = new HashMap<>();
        for (ComboOffer offer : offers) {
            if (!offer.active()) {
                continue;
            }
            usage.merge(offer.firstItemId(), 1, Integer::sum);
            usage.merge(offer.secondItemId(), 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : usage.entrySet()) {
            if (e.getValue() > 1) {
                throw new OverlappingOffersException(e.getKey());
            }
        }

        long discount = 0;
        for (ComboOffer offer : offers) {
            if (!offer.active()) {
                continue;
            }
            Integer qtyA = quantities.get(offer.firstItemId());
            Integer qtyB = quantities.get(offer.secondItemId());
            if (qtyA == null || qtyB == null) {
                continue;
            }
            MenuItem a = catalogue.get(offer.firstItemId());
            MenuItem b = catalogue.get(offer.secondItemId());
            if (a == null || b == null) {
                continue;
            }
            long saving = a.priceMinor() + b.priceMinor() - offer.bundlePriceMinor();
            if (saving <= 0) {
                // A bundle priced at or above the sum of its parts yields no discount.
                // This keeps discountMinor non-negative without inventing a business rule.
                continue;
            }
            long pairs = Math.min(qtyA, qtyB);
            discount = MinorUnits.add(discount, MinorUnits.multiply(saving, (int) pairs, "offerSaving"), "discount");
        }
        return discount;
    }

    public static final class UnknownItemException extends IllegalArgumentException {
        public UnknownItemException(String itemId) {
            super("UNSUPPORTED_ITEM: " + itemId);
        }
    }

    public static final class UnavailableItemException extends IllegalArgumentException {
        public UnavailableItemException(String itemId) {
            super("ITEM_UNAVAILABLE: " + itemId);
        }
    }

    public static final class DuplicateLineException extends IllegalArgumentException {
        public DuplicateLineException(String itemId) {
            super("DUPLICATE_ORDER_LINE: " + itemId);
        }
    }

    public static final class OverlappingOffersException extends IllegalStateException {
        public OverlappingOffersException(String itemId) {
            super("Overlapping 1+1 offers on item: " + itemId);
        }
    }
}
