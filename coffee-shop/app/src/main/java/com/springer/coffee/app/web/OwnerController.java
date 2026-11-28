package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springer.coffee.api.model.PaidOrdersResponse;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.orders.repository.OrderRepository;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** GET /api/v1/owner/orders - authenticated paid queue in deterministic order. */
@RestController
@RequestMapping("/api/v1/owner/orders")
public class OwnerController {

    private final OrderRepository orders;
    private final ObjectMapper mapper;
    private final ApiDtoMapper dtoMapper;

    public OwnerController(OrderRepository orders, ObjectMapper mapper, ApiDtoMapper dtoMapper) {
        this.orders = orders;
        this.mapper = mapper;
        this.dtoMapper = dtoMapper;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PaidOrdersResponse> paidOrders(
            @RequestParam(name = "status", required = false, defaultValue = "PAID") String status) {
        if (!"PAID".equals(status)) {
            throw ApiException.validation("Only status=PAID is supported in this slice");
        }
        ObjectNode root = mapper.createObjectNode();
        ArrayNode array = root.putArray("orders");
        orders.findPaidQueue().forEach(order -> array.add(mapper.valueToTree(order)));
        return ResponseEntity.ok(dtoMapper.toPaidOrders(root));
    }
}
