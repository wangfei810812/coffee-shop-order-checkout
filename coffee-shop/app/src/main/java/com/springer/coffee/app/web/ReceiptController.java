package com.springer.coffee.app.web;

import com.springer.coffee.api.model.ApiReceipt;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.orders.domain.Order;
import com.springer.coffee.orders.repository.OrderRepository;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** GET /api/v1/orders/{id}/receipt - only for PAID orders (409 ORDER_NOT_PAID otherwise). */
@RestController
@RequestMapping("/api/v1/orders")
public class ReceiptController {

    private final OrderRepository orders;
    private final ApiMapper mapper;

    public ReceiptController(OrderRepository orders, ApiMapper mapper) {
        this.orders = orders;
        this.mapper = mapper;
    }

    @GetMapping(value = "/{orderId}/receipt", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiReceipt> receipt(@PathVariable String orderId) {
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
        Order order = orders.findById(id)
                .orElseThrow(() -> new ApiException(
                        ApiErrorCode.ORDER_NOT_FOUND, "Order was not found: " + orderId));
        if (!order.isPaid()) {
            throw new ApiException(
                    ApiErrorCode.ORDER_NOT_PAID,
                    "Receipt is available only after confirmed payment.");
        }
        return ResponseEntity.ok(mapper.toReceipt(order));
    }
}
