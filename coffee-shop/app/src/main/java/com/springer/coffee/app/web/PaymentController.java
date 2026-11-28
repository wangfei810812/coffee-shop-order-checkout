package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.api.model.PaymentResult;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.UUID;

/** POST /api/v1/orders/{id}/payments/mock - deterministic APPROVE/DECLINE. */
@RestController
@RequestMapping("/api/v1/orders")
public class PaymentController {

    private final PaymentService payService;
    private final ObjectMapper mapper;
    private final ApiDtoMapper dtoMapper;

    public PaymentController(PaymentService payService, ObjectMapper mapper, ApiDtoMapper dtoMapper) {
        this.payService = payService;
        this.mapper = mapper;
        this.dtoMapper = dtoMapper;
    }

    @PostMapping(value = "/{orderId}/payments/mock",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PaymentResult> pay(
            @PathVariable String orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            HttpServletRequest request) throws IOException {
        if (idemKey == null || idemKey.isBlank()) {
            throw ApiException.validation("Idempotency-Key header is required");
        }
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
        byte[] raw = request.getInputStream().readAllBytes();
        String requestId = MDC.get(CorrelationIdFilter.MDC_KEY);
        PaymentService.PayResult result =
                payService.pay(id, raw, idemKey, requestId);
        JsonNode body = mapper.readTree(result.resultJson());
        return ResponseEntity.status(result.status()).body(dtoMapper.toPaymentResult(body));
    }
}
