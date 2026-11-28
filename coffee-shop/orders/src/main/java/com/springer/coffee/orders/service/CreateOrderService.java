package com.springer.coffee.orders.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.api.model.ApiCreateOrderRequest;
import com.springer.coffee.api.model.ApiCreateOrderRequestItemsInner;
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

    private final OrderRepository orderRepository;
    private final CatalogRepository catalogRepository;
    private final IdempotencyStore idempotencyStore;
    private final PayloadCanonicalizer payloadCanonicalizer;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final TransactionTemplate transactionTemplate;

    public CreateOrderService(OrderRepository orderRepository,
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
    public CreateResult create(byte[] rawJson, String idemKey, String requestId) {
        validateKey(idemKey);
        return create(bind(rawJson), idemKey, requestId);
    }

    /**
     * @param dto       validated request DTO; its projection is the semantic identity
     * @param idemKey   CREATE-scope idempotency key
     * @param requestId correlation id for the log line
     */
    public CreateResult create(ApiCreateOrderRequest dto, String idemKey, String requestId) {
        validateKey(idemKey);
        // The validated DTO is the canonical payload: binding already dropped undeclared
        // fields and rejected non-integer quantities, so hashing the projection compares
        // exactly the declared field values.
        String hash = payloadCanonicalizer.hash(objectMapper.valueToTree(dto));

        // Scope/key stay in MDC for every log line emitted by this call, including the
        // transaction callback; close() restores the previous request-only context.
        try (MdcContext ignored = MdcContext.of()
                .put(MdcKeys.IDEM_SCOPE, "CREATE")
                .put(MdcKeys.IDEM_KEY, idemKey)) {
            log.debug("create_order_started hash={}", hash);

            String replay = idempotencyStore.replayOrThrow("CREATE", idemKey, hash);
            if (replay != null) {
                log.info("create_idempotency_replay hash={}", hash);
                return new CreateResult(201, readOrder(replay), replay);
            }

            try {
                Created created = transactionTemplate.execute(status -> {
                    Order order = createInTransaction(dto);
                    String json = write(order);
                    idempotencyStore.insert("CREATE", idemKey, hash, order.id().toString(), 201, json, requestId);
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
                String stored = idempotencyStore.replayOrThrow("CREATE", idemKey, hash);
                if (stored == null) {
                    log.warn("create_idempotency_race_unresolved hash={}", hash);
                    throw concurrentWinner;
                }
                log.info("create_idempotency_race_replay hash={}", hash);
                return new CreateResult(201, readOrder(stored), stored);
            }
        }
    }

    private Order createInTransaction(ApiCreateOrderRequest dto) {
        CreateDraft draft = parseDraft(dto);

        // Advisory stock check only: no inventory write at creation (ADR-001).
        var items = catalogRepository.findAllItems();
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
            if (catalogRepository.availableStock(line.itemId()) < line.quantity()) {
                throw ApiException.insufficientStock(
                        "Requested quantity is not available for " + line.itemId());
            }
        }

        PricingEngine.Breakdown breakdown =
                PricingEngine.price(draft.lines(), items, catalogRepository.findActiveOffers());

        Order order = new Order(
                UUID.randomUUID(),
                orderRepository.nextOrderNumber(),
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
        orderRepository.insert(order);
        return order;
    }

    /**
     * Binds raw bytes to the generated DTO and applies the same generated constraints the
     * controller's {@code @Valid @RequestBody} applies. HTTP callers are validated before
     * reaching the service, so this exists for the direct byte-array entry point only.
     */
    private ApiCreateOrderRequest bind(byte[] rawJson) {
        try {
            ApiCreateOrderRequest dto = objectMapper.readValue(rawJson, ApiCreateOrderRequest.class);
            if (dto == null) {
                throw ApiException.validation("Request body must be a JSON object");
            }
            Set<ConstraintViolation<ApiCreateOrderRequest>> violations = validator.validate(dto);
            if (!violations.isEmpty()) {
                throw ApiException.validation("Request body violates the contract: "
                        + violations.iterator().next().getPropertyPath());
            }
            return dto;
        } catch (java.io.IOException e) {
            throw ApiException.validation("Malformed JSON body");
        }
    }

    /**
     * Converts an already-validated DTO into the domain draft. Bean Validation runs at the
     * web edge ({@code @Valid}) or in {@link #bind(byte[])} for direct callers; what remains
     * here is the not-blank semantics that {@code minLength: 1} cannot express.
     */
    private CreateDraft parseDraft(ApiCreateOrderRequest dto) {
        // minLength: 1 does not exclude an all-whitespace string, so that semantic check
        // stays here rather than being encoded as a private contract literal.
        if (dto.getCustomerName().isBlank()) {
            throw ApiException.validation("customerName must not be blank");
        }
        for (ApiCreateOrderRequestItemsInner item : dto.getItems()) {
            if (item.getItemId().isBlank()) {
                throw ApiException.validation("itemId must not be blank");
            }
        }
        return new CreateDraft(dto.getCustomerName(), dto.getItems().stream()
                .map(item -> new PricingEngine.LineInput(item.getItemId(), item.getQuantity()))
                .toList());
    }

    private record Created(Order order, String json) {}

    private record CreateDraft(String customerName, List<PricingEngine.LineInput> lines) {}

    private String write(Order order) {
        try {
            return objectMapper.writeValueAsString(order);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize order", e);
        }
    }

    /** Rebuild the typed aggregate from a stored snapshot so replay takes the same DTO path. */
    private Order readOrder(String snapshot) {
        try {
            return objectMapper.readValue(snapshot, Order.class);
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
