package com.springer.coffee.catalog.domain;

/** Catalogue read model used by pricing and inventory checks. Immutable. */
public record MenuItem(
        String id,
        String categoryId,
        String name,
        long priceMinor,
        String currency,
        int availableStock,
        boolean available) {

    public MenuItem {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("item id required");
        }
        if (priceMinor < 0) {
            throw new IllegalArgumentException("priceMinor must be >= 0");
        }
        if (availableStock < 0) {
            throw new IllegalArgumentException("availableStock must be >= 0");
        }
    }
}
