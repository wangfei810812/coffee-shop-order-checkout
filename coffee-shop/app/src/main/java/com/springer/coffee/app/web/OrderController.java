package com.springer.coffee.app.web;

import com.springer.coffee.api.model.ApiCreateOrderRequest;
import com.springer.coffee.api.model.ApiOrder;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.repository.OrderRepository;
import com.springer.coffee.orders.service.CreateOrderService;
import jakarta.validation.Valid;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Customer order endpoints: create (201), get by id (200/404). */
@RestController
@Validated
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final CreateOrderService createOrderService;
    private final OrderRepository orderRepository;
    private final ApiMapper apiMapper;

    public OrderController(CreateOrderService createOrderService,
                           OrderRepository orderRepository,
                           ApiMapper apiMapper) {
        this.createOrderService = createOrderService;
        this.orderRepository = orderRepository;
        this.apiMapper = apiMapper;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiOrder> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @Valid @RequestBody ApiCreateOrderRequest dto) {
        if (idemKey == null || idemKey.isBlank()) {
            throw ApiException.validation("Idempotency-Key header is required");
        }
        String requestId = MDC.get(CorrelationIdFilter.MDC_KEY);
        CreateOrderService.CreateResult result = createOrderService.create(dto, idemKey, requestId);
        return ResponseEntity.status(HttpStatus.CREATED).body(apiMapper.toOrder(result.order()));
    }

    @GetMapping(value = "/{orderId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiOrder> get(@PathVariable String orderId) {
        UUID id = parseId(orderId);
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new ApiException(
                        ApiErrorCode.ORDER_NOT_FOUND, "Order was not found: " + orderId));
        return ResponseEntity.ok(apiMapper.toOrder(order));
    }

    private static UUID parseId(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
    }
}
