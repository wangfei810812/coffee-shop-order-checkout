package com.springer.coffee.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.catalog.repository.CatalogRepository;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.idempotency.PayloadCanonicalizer;
import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.repository.IdempotencyStore;
import com.springer.coffee.orders.repository.OrderRepository;
import com.springer.coffee.payment.domain.PaymentOutcome;
import com.springer.coffee.payment.domain.PaymentStateMachine;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Mock payment with the single critical invariant: an APPROVE performs exactly one
 * atomic (stock check + stock decrement + PAID transition + success command) commit.
 *
 * <p>Two independent idempotency layers (ADR-003):
 * <ol>
 *   <li>PAY-scope key replay of the original response;</li>
 *   <li>order-state guard: once PAID, any key and any outcome is a harmless no-op.</li>
 * </ol>
 */
@Service
public class PaymentService {

    public record PayResult(int status, String resultJson) {}

    private final OrderRepository orders;
    private final CatalogRepository catalog;
    private final IdempotencyStore idempotency;
    private final PayloadCanonicalizer canonicalizer;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public PaymentService(OrderRepository orders,
                          CatalogRepository catalog,
                          IdempotencyStore idempotency,
                          PayloadCanonicalizer canonicalizer,
                          ObjectMapper mapper,
                          PlatformTransactionManager transactionManager) {
        this.orders = orders;
        this.catalog = catalog;
        this.idempotency = idempotency;
        this.canonicalizer = canonicalizer;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public PayResult pay(UUID orderId, byte[] rawJson, String idemKey, String requestId) {
        validateKey(idemKey);
        String hash = canonicalizer.hash(rawJson);
        String replay = idempotency.replayOrThrow("PAY", idemKey, hash);
        if (replay != null) {
            return new PayResult(200, replay);
        }

        try {
            return tx.execute(status -> payInTransaction(orderId, rawJson, idemKey, hash, requestId));
        } catch (DuplicateKeyException concurrentWinner) {
            String stored = idempotency.replayOrThrow("PAY", idemKey, hash);
            if (stored == null) {
                throw concurrentWinner;
            }
            return new PayResult(200, stored);
        }
    }

    private PayResult payInTransaction(UUID orderId, byte[] rawJson, String idemKey,
                                       String hash, String requestId) {
        PaymentOutcome outcome = parseOutcome(rawJson);

        // Lock the order row first: all approvals of the same order serialise here.
        Order order = orders.lockByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(
                        ApiErrorCode.ORDER_NOT_FOUND, "Order was not found: " + orderId));

        PaymentStateMachine.Decision decision =
                PaymentStateMachine.decide(order.status(), outcome);

        Order current = order;
        if (decision.shouldTransition()) {
            List<String> itemIds = order.lines().stream().map(l -> l.itemId()).toList();
            // Lock inventory in a deterministic order to avoid deadlock with other baskets.
            catalog.lockItemsForUpdate(itemIds);
            for (var line : order.lines()) {
                if (!catalog.decrementIfAvailable(line.itemId(), line.quantity())) {
                    throw ApiException.insufficientStock(
                            "Requested quantity is not available for " + line.itemId());
                }
            }
            Instant paidAt = Instant.now();
            if (!orders.transitionToPaid(orderId, paidAt, order.version())) {
                throw new IllegalStateException("Concurrent transition detected; transaction must roll back");
            }
            current = orders.findById(orderId).orElseThrow();
        }

        String outcomeText = decision.replayOutcome() != null
                ? decision.replayOutcome()
                : (outcome.isApprove() ? "APPROVED" : "DECLINED");
        String json = writeResult(outcomeText, current);
        idempotency.insert("PAY", idemKey, hash, orderId.toString(), 200, json, requestId);
        return new PayResult(200, json);
    }

    private PaymentOutcome parseOutcome(byte[] rawJson) {
        try {
            var node = mapper.readTree(rawJson);
            var outcomeNode = node == null ? null : node.get("outcome");
            if (outcomeNode == null || !outcomeNode.isTextual()) {
                throw ApiException.validation("outcome must be APPROVE or DECLINE");
            }
            return PaymentOutcome.valueOf(outcomeNode.asText());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("outcome must be APPROVE or DECLINE");
        } catch (java.io.IOException e) {
            throw ApiException.validation("Malformed JSON body");
        }
    }

    private String writeResult(String outcome, Order order) {
        try {
            var root = mapper.createObjectNode();
            root.put("outcome", outcome);
            root.set("order", mapper.valueToTree(order));
            return mapper.writeValueAsString(root);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize payment result", e);
        }
    }

    private static void validateKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw ApiException.validation("Idempotency-Key must be 8..128 characters");
        }
    }
}
