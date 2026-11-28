package com.springer.coffee.orders.repository;

import com.springer.coffee.common.error.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

/**
 * Composite-key idempotency store. The UNIQUE(scope, idem_key) constraint is the
 * concurrency backstop; application-level SELECT-then-INSERT alone would be a race (ADR-003).
 */
@Repository
public class IdempotencyStore {

    public record Record(String scope, String key, String payloadHash, String resourceId,
                         int responseStatus, String responseSnapshot, String requestId, Instant createdAt) {}

    private final JdbcTemplate jdbcTemplate;

    public IdempotencyStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Record> find(String scope, String key) {
        return jdbcTemplate.query("SELECT scope, idem_key, payload_hash, resource_id, response_status, "
                        + "response_snapshot, request_id, created_at "
                        + "FROM idempotency_record WHERE scope = ? AND idem_key = ?",
                (rs, rowNum) -> new Record(
                        rs.getString("scope"),
                        rs.getString("idem_key"),
                        rs.getString("payload_hash"),
                        rs.getString("resource_id"),
                        rs.getInt("response_status"),
                        rs.getString("response_snapshot"),
                        rs.getString("request_id"),
                        rs.getTimestamp("created_at").toInstant()),
                scope, key).stream().findFirst();
    }

    /** Returns the stored response JSON, or throws the stable conflict error. */
    public String replayOrThrow(String scope, String key, String payloadHash) {
        Optional<Record> existing = find(scope, key);
        if (existing.isEmpty()) {
            return null;
        }
        if (!existing.get().payloadHash().equals(payloadHash)) {
            throw ApiException.idempotencyReused();
        }
        return existing.get().responseSnapshot();
    }

    /**
     * Inserts the success record. Throws DuplicateKeyException on a concurrent winner;
     * the caller resolves that by re-reading and comparing hashes (replay vs conflict).
     */
    public void insert(String scope, String key, String payloadHash, String resourceId,
                       int responseStatus, String responseSnapshot, String requestId) {
        try {
            jdbcTemplate.update("INSERT INTO idempotency_record (scope, idem_key, payload_hash, resource_id, "
                            + "response_status, response_snapshot, request_id, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?)",
                    scope, key, payloadHash, resourceId, responseStatus,
                    responseSnapshot, requestId, Timestamp.from(Instant.now()));
        } catch (DuplicateKeyException e) {
            throw e;
        }
    }
}
