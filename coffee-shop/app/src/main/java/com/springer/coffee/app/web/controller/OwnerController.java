package com.springer.coffee.app.web.controller;

import com.springer.coffee.api.model.ApiPaidOrdersResponse;
import com.springer.coffee.app.web.mapper.ApiMapper;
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

    private final OrderRepository orderRepository;
    private final ApiMapper apiMapper;

    public OwnerController(OrderRepository orderRepository, ApiMapper apiMapper) {
        this.orderRepository = orderRepository;
        this.apiMapper = apiMapper;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiPaidOrdersResponse> paidOrders(
            @RequestParam(name = "status", required = false, defaultValue = "PAID") String status) {
        if (!"PAID".equals(status)) {
            throw ApiException.validation("Only status=PAID is supported in this slice");
        }
        return ResponseEntity.ok(apiMapper.toPaidOrders(
                new ApiMapper.PaidOrdersView(orderRepository.findPaidQueue())));
    }
}
