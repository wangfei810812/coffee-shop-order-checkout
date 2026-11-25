package com.springer.coffee.catalog.domain;

/** Active 1+1 offer: distinct items A/B with a fixed bundle price. */
public record ComboOffer(
        String id,
        String name,
        String firstItemId,
        String secondItemId,
        long bundlePriceMinor,
        boolean active) {

    public ComboOffer {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("offer id required");
        }
        if (firstItemId == null || secondItemId == null || firstItemId.equals(secondItemId)) {
            throw new IllegalArgumentException("1+1 offer must reference two distinct items");
        }
        if (bundlePriceMinor < 0) {
            throw new IllegalArgumentException("bundlePriceMinor must be >= 0");
        }
    }
}
