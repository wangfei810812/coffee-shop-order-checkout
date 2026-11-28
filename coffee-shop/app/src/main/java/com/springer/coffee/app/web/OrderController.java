package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.api.model.Order;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.orders.repository.OrderRepository;
import com.springer.coffee.orders.service.CreateOrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.UUID;

/** Customer order endpoints: create (201), get by id (200/404). */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final CreateOrderService createService;
    private final OrderRepository orders;
    private final ObjectMapper mapper;
    private final ApiDtoMapper dtoMapper;

    public OrderController(CreateOrderService createService, OrderRepository orders,
                           ObjectMapper mapper, ApiDtoMapper dtoMapper) {
        this.createService = createService;
        this.orders = orders;
        this.mapper = mapper;
        this.dtoMapper = dtoMapper;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Order> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            HttpServletRequest request) throws IOException {
        if (idemKey == null || idemKey.isBlank()) {
            throw ApiException.validation("Idempotency-Key header is required");
        }
        byte[] raw = request.getInputStream().readAllBytes();
        String requestId = MDC.get(CorrelationIdFilter.MDC_KEY);
        CreateOrderService.CreateResult result = createService.create(raw, idemKey, requestId);
        JsonNode body = mapper.readTree(result.orderJson());
        return ResponseEntity.status(HttpStatus.CREATED).body(dtoMapper.toOrder(body));
    }

    @GetMapping(value = "/{orderId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Order> get(@PathVariable String orderId) {
        UUID id = parseId(orderId);
        com.springer.coffee.orders.domain.Order order = orders.findById(id)
                .orElseThrow(() -> new ApiException(
                        ApiErrorCode.ORDER_NOT_FOUND, "Order was not found: " + orderId));
        return ResponseEntity.ok(dtoMapper.toOrder(mapper.valueToTree(order)));
    }

    private static UUID parseId(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
    }
}
