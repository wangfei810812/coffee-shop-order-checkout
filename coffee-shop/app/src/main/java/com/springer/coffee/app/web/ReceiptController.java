package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springer.coffee.api.model.Receipt;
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
    private final ObjectMapper mapper;
    private final ApiDtoMapper dtoMapper;

    public ReceiptController(OrderRepository orders, ObjectMapper mapper, ApiDtoMapper dtoMapper) {
        this.orders = orders;
        this.mapper = mapper;
        this.dtoMapper = dtoMapper;
    }

    @GetMapping(value = "/{orderId}/receipt", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Receipt> receipt(@PathVariable String orderId) {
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
        ObjectNode root = mapper.createObjectNode();
        root.put("orderNumber", order.orderNumber());
        root.put("customerName", order.customerName());
        root.put("currency", order.currency());
        root.put("subtotalMinor", order.subtotalMinor());
        root.put("discountMinor", order.discountMinor());
        root.put("totalMinor", order.totalMinor());
        root.put("paidAt", order.paidAt().toString());
        root.set("lines", mapper.valueToTree(order.lines()));
        return ResponseEntity.ok(dtoMapper.toReceipt(root));
    }
}
