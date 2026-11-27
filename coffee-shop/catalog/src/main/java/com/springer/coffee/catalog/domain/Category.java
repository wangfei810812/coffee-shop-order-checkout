package com.springer.coffee.catalog.domain;

/**
 * Menu section reference data. The display name belongs to the database, not to the
 * controller: an owner can rename a section without a redeploy.
 */
public record Category(String id, String name) {

    public Category {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("category id required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("category name required");
        }
    }
}
