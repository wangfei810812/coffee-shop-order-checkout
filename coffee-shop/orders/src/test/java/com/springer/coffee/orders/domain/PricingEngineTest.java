package com.springer.coffee.orders.domain;

import com.springer.coffee.catalog.domain.ComboOffer;
import com.springer.coffee.catalog.domain.MenuItem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PricingEngineTest {

    private final Map<String, MenuItem> catalogue = Map.of(
            "cappuccino", new MenuItem("cappuccino", "beverages", "Cappuccino", 450, "USD", 10, true),
            "croissant", new MenuItem("croissant", "bakery", "Croissant", 350, "USD", 8, true),
            "cookie", new MenuItem("cookie", "bakery", "Cookie", 250, "USD", 12, true));

    private final List<ComboOffer> offers = List.of(
            new ComboOffer("coffee-pastry", "Coffee and pastry", "cappuccino", "croissant", 700, true));

    @Test
    void referenceCart_isPricedExactlyAsFixture() {
        PricingEngine.Breakdown b = PricingEngine.price(
                List.of(
                        new PricingEngine.LineInput("cappuccino", 2),
                        new PricingEngine.LineInput("croissant", 1)),
                catalogue, offers);

        assertThat(b.subtotalMinor()).isEqualTo(1250L);
        assertThat(b.discountMinor()).isEqualTo(100L);
        assertThat(b.totalMinor()).isEqualTo(1150L);
        assertThat(b.currency()).isEqualTo("USD");
        assertThat(b.lines()).hasSize(2);
        assertThat(b.lines().get(0).lineTotalMinor()).isEqualTo(900L);
        assertThat(b.lines().get(1).lineTotalMinor()).isEqualTo(350L);
        assertThat(b.lines().get(0).nameSnapshot()).isEqualTo("Cappuccino");
    }

    @Test
    void minQuantityGovernsEligiblePairs() {
        PricingEngine.Breakdown b = PricingEngine.price(
                List.of(
                        new PricingEngine.LineInput("cappuccino", 3),
                        new PricingEngine.LineInput("croissant", 1)),
                catalogue, offers);
        assertThat(b.discountMinor()).isEqualTo(100L); // only 1 pair
    }

    @Test
    void noOfferPairMeansNoDiscount() {
        PricingEngine.Breakdown b = PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 2)), catalogue, offers);
        assertThat(b.discountMinor()).isZero();
        assertThat(b.totalMinor()).isEqualTo(900L);
    }

    @Test
    void inactiveOfferIsIgnored() {
        List<ComboOffer> inactive = List.of(
                new ComboOffer("coffee-pastry", "Coffee and pastry", "cappuccino", "croissant", 700, false));
        PricingEngine.Breakdown b = PricingEngine.price(
                List.of(
                        new PricingEngine.LineInput("cappuccino", 2),
                        new PricingEngine.LineInput("croissant", 1)),
                catalogue, inactive);
        assertThat(b.discountMinor()).isZero();
        assertThat(b.totalMinor()).isEqualTo(1250L);
    }

    @Test
    void unknownItemIsRejectedWithStableMarker() {
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(new PricingEngine.LineInput("latte", 1)), catalogue, offers))
                .isInstanceOf(PricingEngine.UnknownItemException.class)
                .hasMessageContaining("UNSUPPORTED_ITEM");
    }

    @Test
    void unavailableItemIsRejected() {
        Map<String, MenuItem> withUnavailable = new java.util.HashMap<>(catalogue);
        withUnavailable.put("cookie", new MenuItem("cookie", "bakery", "Cookie", 250, "USD", 12, false));
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(new PricingEngine.LineInput("cookie", 1)), withUnavailable, offers))
                .isInstanceOf(PricingEngine.UnavailableItemException.class)
                .hasMessageContaining("ITEM_UNAVAILABLE");
    }

    @Test
    void outOfRangeQuantityIsRejected() {
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 21)), catalogue, offers))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1..20");
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 0)), catalogue, offers))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void duplicateLineIsRejected() {
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(
                        new PricingEngine.LineInput("cappuccino", 1),
                        new PricingEngine.LineInput("cappuccino", 2)),
                catalogue, offers))
                .isInstanceOf(PricingEngine.DuplicateLineException.class)
                .hasMessageContaining("DUPLICATE_ORDER_LINE");
    }

    @Test
    void overlappingOffersAreRejectedNotDoubleCounted() {
        List<ComboOffer> overlapping = List.of(
                new ComboOffer("c-p", "x", "cappuccino", "croissant", 700, true),
                new ComboOffer("c-k", "y", "cappuccino", "cookie", 600, true));
        assertThatThrownBy(() -> PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 1)), catalogue, overlapping))
                .isInstanceOf(PricingEngine.OverlappingOffersException.class);
    }

    @Test
    void emptyCartIsRejected() {
        assertThatThrownBy(() -> PricingEngine.price(List.of(), catalogue, offers))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pricingIsPure_catalogueMutationDoesNotAlterEarlierSnapshot() {
        PricingEngine.Breakdown before = PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 2)), catalogue, offers);
        Map<String, MenuItem> changed = new java.util.HashMap<>(catalogue);
        changed.put("cappuccino", new MenuItem("cappuccino", "beverages", "Cappuccino", 999, "USD", 10, true));
        PricingEngine.Breakdown after = PricingEngine.price(
                List.of(new PricingEngine.LineInput("cappuccino", 2)), changed, offers);

        assertThat(before.totalMinor()).isEqualTo(900L);
        assertThat(after.totalMinor()).isEqualTo(1998L);
        // The earlier breakdown object itself is unchanged: the price snapshot is a value.
        assertThat(before.lines().get(0).unitPriceMinor()).isEqualTo(450L);
    }
}
