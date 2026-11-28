package com.springer.coffee.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.api.model.ApiMockPaymentRequest;
import com.springer.coffee.catalog.repository.CatalogRepository;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.idempotency.PayloadCanonicalizer;
import com.springer.coffee.common.logging.MdcContext;
import com.springer.coffee.common.logging.MdcKeys;
import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.repository.IdempotencyStore;
import com.springer.coffee.orders.repository.OrderRepository;
import com.springer.coffee.payment.domain.PaymentOutcome;
import com.springer.coffee.payment.domain.PaymentStateMachine;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Set;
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

    /**
     * @param status     HTTP status for the response
     * @param outcome    wire outcome ("APPROVED"/"DECLINED") for the typed result DTO
     * @param order      typed aggregate for web-layer DTO mapping (no JsonNode round-trip)
     * @param resultJson verbatim response snapshot, retained for idempotency audit and byte-identical replay
     */
    public record PayResult(int status, String outcome, Order order, String resultJson) {}

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final OrderRepository orderRepository;
    private final CatalogRepository catalogRepository;
    private final IdempotencyStore idempotencyStore;
    private final PayloadCanonicalizer payloadCanonicalizer;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;

    public PaymentService(OrderRepository orderRepository,
                          CatalogRepository catalogRepository,
                          IdempotencyStore idempotencyStore,
                          PayloadCanonicalizer payloadCanonicalizer,
                          ObjectMapper objectMapper,
                          Validator validator,
                          PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.catalogRepository = catalogRepository;
        this.idempotencyStore = idempotencyStore;
        this.payloadCanonicalizer = payloadCanonicalizer;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Convenience overload for direct callers that hold only the raw request bytes. */
    public PayResult pay(UUID orderId, byte[] rawJson, String idemKey, String requestId) {
        return pay(orderId, bindRequest(rawJson), idemKey, requestId);
    }

    /**
     * @param dto       validated request DTO; its projection is the semantic identity
     * @param idemKey   PAY-scope idempotency key
     * @param requestId correlation id for the log line
     */
    public PayResult pay(UUID orderId, ApiMockPaymentRequest dto, String idemKey, String requestId) {
        validateKey(idemKey);
        PaymentOutcome outcome = PaymentOutcome.valueOf(dto.getOutcome().name());
        // The validated DTO is the canonical payload: only "outcome" is declared, so the
        // projection compares exactly that field and drops anything else the client sent.
        String hash = payloadCanonicalizer.hash(objectMapper.valueToTree(dto));

        try (MdcContext ignored = MdcContext.of()
                .put(MdcKeys.ORDER_ID, orderId.toString())
                .put(MdcKeys.IDEM_SCOPE, "PAY")
                .put(MdcKeys.IDEM_KEY, idemKey)) {
            log.debug("payment_started hash={}", hash);

            String replay = idempotencyStore.replayOrThrow("PAY", idemKey, hash);
            if (replay != null) {
                log.info("payment_idempotency_replay hash={}", hash);
                return typedResult(200, replay);
            }

            try {
                PaymentTxResult result = transactionTemplate.execute(
                        status -> payInTransaction(orderId, outcome, idemKey, hash, requestId));
                // Emit state-changing milestones only after the whole transaction commits.
                if (result.transitioned()) {
                    log.info("payment_approved orderId={} version={} paidAt={}",
                            orderId, result.order().version(), result.order().paidAt());
                } else if ("DECLINED".equals(result.outcomeText())) {
                    log.info("payment_declined orderId={} version={}", orderId, result.order().version());
                } else {
                    log.info("payment_noop_after_paid orderId={} outcome={} version={}",
                            orderId, result.outcomeText(), result.order().version());
                }
                return new PayResult(200, result.outcomeText(), result.order(), result.json());
            } catch (DuplicateKeyException concurrentWinner) {
                String stored = idempotencyStore.replayOrThrow("PAY", idemKey, hash);
                if (stored == null) {
                    log.warn("payment_idempotency_race_unresolved hash={}", hash);
                    throw concurrentWinner;
                }
                log.info("payment_idempotency_race_replay hash={}", hash);
                return typedResult(200, stored);
            }
        }
    }

    private PaymentTxResult payInTransaction(UUID orderId, PaymentOutcome outcome, String idemKey,
                                             String hash, String requestId) {

        // Lock the order row first: all approvals of the same order serialise here.
        Order order = orderRepository.lockByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(
                        ApiErrorCode.ORDER_NOT_FOUND, "Order was not found: " + orderId));

        PaymentStateMachine.Decision decision =
                PaymentStateMachine.decide(order.status(), outcome);

        Order current = order;
        if (decision.shouldTransition()) {
            List<String> itemIds = order.lines().stream().map(l -> l.itemId()).toList();
            // Lock inventory in a deterministic order to avoid deadlock with other baskets.
            catalogRepository.lockItemsForUpdate(itemIds);
            for (var line : order.lines()) {
                if (!catalogRepository.decrementIfAvailable(line.itemId(), line.quantity())) {
                    log.warn("payment_stock_shortage itemId={} requested={}",
                            line.itemId(), line.quantity());
                    throw ApiException.insufficientStock(
                            "Requested quantity is not available for " + line.itemId());
                }
            }
            Instant paidAt = Instant.now();
            if (!orderRepository.transitionToPaid(orderId, paidAt, order.version())) {
                throw new IllegalStateException("Concurrent transition detected; transaction must roll back");
            }
            current = orderRepository.findById(orderId).orElseThrow();
        }

        String outcomeText = decision.replayOutcome() != null
                ? decision.replayOutcome()
                : (outcome.isApprove() ? "APPROVED" : "DECLINED");
        String json = writeResult(outcomeText, current);
        idempotencyStore.insert("PAY", idemKey, hash, orderId.toString(), 200, json, requestId);
        return new PaymentTxResult(json, outcomeText, decision.shouldTransition(), current);
    }

    private record PaymentTxResult(String json, String outcomeText, boolean transitioned, Order order) {}

    /**
     * Binds the raw bytes to the contract-generated DTO and applies its constraints. HTTP
     * callers are already validated by {@code @Valid}; this serves the byte-array entry point.
     */
    private ApiMockPaymentRequest bindRequest(byte[] rawJson) {
        ApiMockPaymentRequest dto;
        try {
            dto = objectMapper.readValue(rawJson, ApiMockPaymentRequest.class);
        } catch (java.io.IOException | IllegalArgumentException e) {
            throw ApiException.validation("outcome must be APPROVE or DECLINE");
        }
        // A JSON literal `null` binds to a null DTO; Validator.validate(null) would throw
        // IllegalArgumentException instead of reporting a contract violation.
        if (dto == null) {
            throw ApiException.validation("Request body must be a JSON object");
        }
        Set<ConstraintViolation<ApiMockPaymentRequest>> violations = validator.validate(dto);
        if (!violations.isEmpty()) {
            throw ApiException.validation("outcome must be APPROVE or DECLINE");
        }
        return dto;
    }

    private String writeResult(String outcome, Order order) {
        try {
            var root = objectMapper.createObjectNode();
            root.put("outcome", outcome);
            root.set("order", objectMapper.valueToTree(order));
            return objectMapper.writeValueAsString(root);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize payment result", e);
        }
    }

    /** Rebuild typed values from a stored snapshot so replay takes the same DTO path. */
    private PayResult typedResult(int status, String snapshot) {
        try {
            var root = objectMapper.readTree(snapshot);
            String outcome = root.get("outcome").asText();
            Order order = objectMapper.treeToValue(root.get("order"), Order.class);
            return new PayResult(status, outcome, order, snapshot);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot read stored payment snapshot", e);
        }
    }

    private static void validateKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw ApiException.validation("Idempotency-Key must be 8..128 characters");
        }
    }
}
