package com.springer.coffee.catalog.repository;

import com.springer.coffee.catalog.domain.Category;
import com.springer.coffee.catalog.domain.ComboOffer;
import com.springer.coffee.catalog.domain.MenuItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Catalogue reads and inventory writes. All access is via JdbcTemplate so the
 * transaction boundary is explicit and no ORM can silently reorder statements.
 */
@Repository
public class CatalogRepository {

    private final JdbcTemplate jdbcTemplate;

    public CatalogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Menu sections keyed by id, in id order. Names are reference data owned by the
     * database, so renaming a section is a data change rather than a code change.
     */
    public Map<String, Category> findAllCategories() {
        Map<String, Category> out = new LinkedHashMap<>();
        jdbcTemplate.query("SELECT id, name FROM category ORDER BY id",
                rs -> {
                    String id = rs.getString("id");
                    out.put(id, new Category(id, rs.getString("name")));
                });
        return out;
    }

    /** Full current catalogue; used to build the pricing snapshot at order creation. */
    public Map<String, MenuItem> findAllItems() {
        Map<String, MenuItem> out = new LinkedHashMap<>();
        jdbcTemplate.query("SELECT id, category_id, name, price_minor, currency, available_stock, available "
                        + "FROM menu_item ORDER BY id",
                rs -> {
                    out.put(rs.getString("id"), new MenuItem(
                            rs.getString("id"),
                            rs.getString("category_id"),
                            rs.getString("name"),
                            rs.getLong("price_minor"),
                            rs.getString("currency"),
                            rs.getInt("available_stock"),
                            rs.getBoolean("available")));
                });
        return out;
    }

    /** Currently active offers (pricing ignores inactive ones). */
    public List<ComboOffer> findActiveOffers() {
        return jdbcTemplate.query("SELECT id, name, first_item_id, second_item_id, bundle_price_minor, active "
                        + "FROM combo_offer WHERE active = TRUE ORDER BY id",
                (rs, rowNum) -> new ComboOffer(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("first_item_id"),
                        rs.getString("second_item_id"),
                        rs.getLong("bundle_price_minor"),
                        rs.getBoolean("active")));
    }

    /**
     * Lock inventory rows in a deterministic order (lexicographic by item id) to prevent
     * deadlocks when two approvals touch overlapping baskets. Must be called inside the
     * APPROVE transaction.
     */
    public void lockItemsForUpdate(List<String> itemIds) {
        List<String> sorted = itemIds.stream().distinct().sorted().toList();
        for (String id : sorted) {
            jdbcTemplate.queryForObject(
                    "SELECT available_stock FROM menu_item WHERE id = ? FOR UPDATE",
                    Integer.class, id);
        }
    }

    /**
     * Atomic conditional decrement. Returns true only when this call performed the decrement.
     * The WHERE clause plus the DB CHECK(stock >= 0) form two independent guards against
     * negative inventory (ADR-002).
     */
    public boolean decrementIfAvailable(String itemId, int quantity) {
        int updated = jdbcTemplate.update(
                "UPDATE menu_item SET available_stock = available_stock - ?, version = version + 1 "
                        + "WHERE id = ? AND available = TRUE AND available_stock >= ?",
                quantity, itemId, quantity);
        return updated == 1;
    }

    /** Read-only stock snapshot for the advisory check at order creation. */
    public int availableStock(String itemId) {
        Integer stock = jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id = ?", Integer.class, itemId);
        return stock == null ? 0 : stock;
    }

    public boolean exists(String itemId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM menu_item WHERE id = ?", Integer.class, itemId);
        return count != null && count > 0;
    }

    public boolean isAvailable(String itemId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM menu_item WHERE id = ? AND available = TRUE",
                Integer.class, itemId);
        return count != null && count > 0;
    }
}
