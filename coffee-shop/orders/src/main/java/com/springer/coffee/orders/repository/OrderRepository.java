package com.springer.coffee.orders.repository;

import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.domain.OrderStatus;
import com.springer.coffee.orders.domain.PricingEngine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence for the order aggregate.
 *
 * <p>Reads rebuild the aggregate from the price snapshot in order_line; they never join
 * the live catalogue price (ADR-004). Writes use explicit SQL so the transaction boundary
 * and lock order are visible in code rather than hidden behind an ORM.
 */
@Repository
public class OrderRepository {

    private final JdbcTemplate jdbcTemplate;
    private final String nextOrderNumberSql;

    public OrderRepository(JdbcTemplate jdbcTemplate,
                           @Value("${coffee.sql.next-order-number}") String nextOrderNumberSql) {
        this.jdbcTemplate = jdbcTemplate;
        this.nextOrderNumberSql = nextOrderNumberSql;
    }

    /** Allocates the next order number from a DB sequence (never MAX+1). */
    public String nextOrderNumber() {
        Long n = jdbcTemplate.queryForObject(nextOrderNumberSql, Long.class);
        if (n == null) {
            throw new IllegalStateException("order_number_seq returned NULL");
        }
        return String.format("C-%d", n);
    }

    public void insert(Order order) {
        jdbcTemplate.update("INSERT INTO orders (id, order_number, customer_name, status, currency, "
                        + "subtotal_minor, discount_minor, total_minor, version, created_at, paid_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                order.id().toString(),
                order.orderNumber(),
                order.customerName(),
                order.status().name(),
                order.currency(),
                order.subtotalMinor(),
                order.discountMinor(),
                order.totalMinor(),
                order.version(),
                Timestamp.from(order.createdAt()),
                null);

        for (PricingEngine.PricedLine line : order.lines()) {
            jdbcTemplate.update("INSERT INTO order_line (id, order_id, item_id, name_snapshot, "
                            + "unit_price_minor, quantity, line_total_minor) VALUES (?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(),
                    order.id().toString(),
                    line.itemId(),
                    line.nameSnapshot(),
                    line.unitPriceMinor(),
                    line.quantity(),
                    line.lineTotalMinor());
        }
    }

    /**
     * SELECT ... FOR UPDATE inside the APPROVE transaction. Serialises concurrent
     * approvals of the same order so only one can transition it (ADR-002).
     */
    public Optional<Order> lockByIdForUpdate(UUID id) {
        List<Order> found = jdbcTemplate.query(
                "SELECT id, order_number, customer_name, status, currency, subtotal_minor, "
                        + "discount_minor, total_minor, version, created_at, paid_at "
                        + "FROM orders WHERE id = ? FOR UPDATE",
                (rs, rowNum) -> map(rs.getString("id"), rs), id.toString());
        return found.stream().findFirst();
    }

    public Optional<Order> findById(UUID id) {
        List<Order> found = jdbcTemplate.query(
                "SELECT id, order_number, customer_name, status, currency, subtotal_minor, "
                        + "discount_minor, total_minor, version, created_at, paid_at "
                        + "FROM orders WHERE id = ?",
                (rs, rowNum) -> map(rs.getString("id"), rs), id.toString());
        return found.stream().findFirst();
    }

    /** Paid-queue read: paidAt ascending with a stable orderNumber tie-breaker. */
    public List<Order> findPaidQueue() {
        return jdbcTemplate.query("SELECT id, order_number, customer_name, status, currency, subtotal_minor, "
                        + "discount_minor, total_minor, version, created_at, paid_at "
                        + "FROM orders WHERE status = 'PAID' ORDER BY paid_at ASC, order_number ASC",
                (rs, rowNum) -> map(rs.getString("id"), rs));
    }

    /**
     * Conditional state transition. The WHERE guard makes the transition idempotent even
     * if a caller races past the state check; affected row count must be exactly 1.
     */
    public boolean transitionToPaid(UUID id, Instant paidAt, int expectedVersion) {
        return jdbcTemplate.update("UPDATE orders SET status = 'PAID', paid_at = ?, version = version + 1 "
                        + "WHERE id = ? AND status = 'PENDING_PAYMENT' AND version = ?",
                Timestamp.from(paidAt), id.toString(), expectedVersion) == 1;
    }

    private Order map(String id, java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp paid = rs.getTimestamp("paid_at");
        List<PricingEngine.PricedLine> lines = jdbcTemplate.query(
                "SELECT item_id, name_snapshot, unit_price_minor, quantity, line_total_minor "
                        + "FROM order_line WHERE order_id = ? ORDER BY item_id",
                (lineRs, rowNum) -> new PricingEngine.PricedLine(
                        lineRs.getString("item_id"),
                        lineRs.getString("name_snapshot"),
                        lineRs.getLong("unit_price_minor"),
                        lineRs.getInt("quantity"),
                        lineRs.getLong("line_total_minor")),
                id);
        return new Order(
                UUID.fromString(id),
                rs.getString("order_number"),
                rs.getString("customer_name"),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getString("currency"),
                lines,
                rs.getLong("subtotal_minor"),
                rs.getLong("discount_minor"),
                rs.getLong("total_minor"),
                rs.getInt("version"),
                rs.getTimestamp("created_at").toInstant(),
                paid == null ? null : paid.toInstant());
    }
}
