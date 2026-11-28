package com.springer.coffee.orders.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.catalog.repository.CatalogRepository;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.common.idempotency.PayloadCanonicalizer;
import com.springer.coffee.common.logging.MdcContext;
import com.springer.coffee.common.logging.MdcKeys;
import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.domain.OrderStatus;
import com.springer.coffee.orders.domain.PricingEngine;
import com.springer.coffee.orders.repository.IdempotencyStore;
import com.springer.coffee.orders.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Order creation with server-authoritative pricing and CREATE-scope idempotency.
 *
 * <p>The transaction template is explicit so the boundary is visible in code:
 * business writes and the success idempotency record commit together, and a failed
 * validation leaves neither an order nor a success record (ADR-001/003).
 */
@Service
public class CreateOrderService {

    /**
     * @param status    HTTP status for the response
     * @param order     typed aggregate for web-layer DTO mapping (no JsonNode round-trip)
     * @param orderJson verbatim response snapshot, retained for idempotency audit and byte-identical replay
     */
    public record CreateResult(int status, Order order, String orderJson) {}

    private static final Logger log = LoggerFactory.getLogger(CreateOrderService.class);

    private final OrderRepository orders;
    private final CatalogRepository catalog;
    private final IdempotencyStore idempotency;
    private final PayloadCanonicalizer canonicalizer;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public CreateOrderService(OrderRepository orders,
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

    /**
     * @param rawJson   exact request body bytes, used for the semantic hash
     * @param idemKey   CREATE-scope idempotency key
     * @param requestId correlation id for the log line
     */
    public CreateResult create(byte[] rawJson, String idemKey, String requestId) {
        validateKey(idemKey);
        String hash = canonicalizer.hash(rawJson);

        // Scope/key stay in MDC for every log line emitted by this call, including the
        // transaction callback; close() restores the previous request-only context.
        try (MdcContext ignored = MdcContext.of()
                .put(MdcKeys.IDEM_SCOPE, "CREATE")
                .put(MdcKeys.IDEM_KEY, idemKey)) {
            log.debug("create_order_started hash={}", hash);

            String replay = idempotency.replayOrThrow("CREATE", idemKey, hash);
            if (replay != null) {
                log.info("create_idempotency_replay hash={}", hash);
                return new CreateResult(201, readOrder(replay), replay);
            }

            try {
                Created created = tx.execute(status -> {
                    Order order = createInTransaction(rawJson);
                    String json = write(order);
                    idempotency.insert("CREATE", idemKey, hash, order.id().toString(), 201, json, requestId);
                    return new Created(order, json);
                });
                // Log after commit: a rolled-back transaction must never appear as created.
                log.info("order_created orderId={} orderNumber={} totalMinor={} lines={}",
                        created.order().id(), created.order().orderNumber(),
                        created.order().totalMinor(), created.order().lines().size());
                return new CreateResult(201, created.order(), created.json());
            } catch (DuplicateKeyException concurrentWinner) {
                // Another request with the same key won the INSERT race. Re-read to decide
                // between a legitimate replay and a payload conflict.
                String stored = idempotency.replayOrThrow("CREATE", idemKey, hash);
                if (stored == null) {
                    log.warn("create_idempotency_race_unresolved hash={}", hash);
                    throw concurrentWinner;
                }
                log.info("create_idempotency_race_replay hash={}", hash);
                return new CreateResult(201, readOrder(stored), stored);
            }
        }
    }

    private Order createInTransaction(byte[] rawJson) {
        CreateDraft draft = parseDraft(rawJson);

        // Advisory stock check only: no inventory write at creation (ADR-001).
        var items = catalog.findAllItems();
        for (PricingEngine.LineInput line : draft.lines()) {
            if (!items.containsKey(line.itemId())) {
                throw new ApiException(
                        com.springer.coffee.common.error.ApiErrorCode.UNSUPPORTED_ITEM,
                        "Item is not part of the catalogue: " + line.itemId());
            }
            if (!items.get(line.itemId()).available()) {
                throw new ApiException(
                        com.springer.coffee.common.error.ApiErrorCode.ITEM_UNAVAILABLE,
                        "Item is currently not sellable: " + line.itemId());
            }
            if (catalog.availableStock(line.itemId()) < line.quantity()) {
                throw ApiException.insufficientStock(
                        "Requested quantity is not available for " + line.itemId());
            }
        }

        PricingEngine.Breakdown breakdown =
                PricingEngine.price(draft.lines(), items, catalog.findActiveOffers());

        Order order = new Order(
                UUID.randomUUID(),
                orders.nextOrderNumber(),
                draft.customerName(),
                OrderStatus.PENDING_PAYMENT,
                breakdown.currency(),
                breakdown.lines(),
                breakdown.subtotalMinor(),
                breakdown.discountMinor(),
                breakdown.totalMinor(),
                0,
                Instant.now(),
                null);
        orders.insert(order);
        return order;
    }

    private CreateDraft parseDraft(byte[] rawJson) {
        try {
            var node = mapper.readTree(rawJson);
            if (node == null || !node.isObject()) {
                throw ApiException.validation("Request body must be a JSON object");
            }
            var nameNode = node.get("customerName");
            if (nameNode == null || !nameNode.isTextual()
                    || nameNode.asText().isBlank() || nameNode.asText().length() > 80) {
                throw ApiException.validation("customerName must be 1..80 characters");
            }
            var itemsNode = node.get("items");
            if (itemsNode == null || !itemsNode.isArray() || itemsNode.isEmpty()) {
                throw ApiException.validation("items must contain at least one line");
            }
            List<PricingEngine.LineInput> lines = new java.util.ArrayList<>();
            for (var itemNode : itemsNode) {
                var idNode = itemNode.get("itemId");
                var qtyNode = itemNode.get("quantity");
                if (idNode == null || !idNode.isTextual() || idNode.asText().isBlank()) {
                    throw ApiException.validation("itemId required");
                }
                if (qtyNode == null || !qtyNode.isIntegralNumber()
                        || qtyNode.asInt() < 1 || qtyNode.asInt() > 20) {
                    throw ApiException.validation("quantity must be an integer in 1..20");
                }
                lines.add(new PricingEngine.LineInput(idNode.asText(), qtyNode.asInt()));
            }
            return new CreateDraft(nameNode.asText(), List.copyOf(lines));
        } catch (java.io.IOException e) {
            throw ApiException.validation("Malformed JSON body");
        }
    }

    private record Created(Order order, String json) {}

    private record CreateDraft(String customerName, List<PricingEngine.LineInput> lines) {}

    private String write(Order order) {
        try {
            return mapper.writeValueAsString(order);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize order", e);
        }
    }

    /** Rebuild the typed aggregate from a stored snapshot so replay takes the same DTO path. */
    private Order readOrder(String snapshot) {
        try {
            return mapper.readValue(snapshot, Order.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot read stored order snapshot", e);
        }
    }

    private static void validateKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw ApiException.validation("Idempotency-Key must be 8..128 characters");
        }
    }
}
