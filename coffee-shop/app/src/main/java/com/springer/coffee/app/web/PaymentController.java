package com.springer.coffee.app.web;

import com.springer.coffee.api.model.ApiMockPaymentRequest;
import com.springer.coffee.api.model.ApiPaymentResult;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** POST /api/v1/orders/{id}/payments/mock - deterministic APPROVE/DECLINE. */
@RestController
@Validated
@RequestMapping("/api/v1/orders")
public class PaymentController {

    private final PaymentService paymentService;
    private final ApiMapper apiMapper;

    public PaymentController(PaymentService paymentService, ApiMapper apiMapper) {
        this.paymentService = paymentService;
        this.apiMapper = apiMapper;
    }

    @PostMapping(value = "/{orderId}/payments/mock",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiPaymentResult> pay(
            @PathVariable String orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @Valid @RequestBody ApiMockPaymentRequest dto) {
        if (idemKey == null || idemKey.isBlank()) {
            throw ApiException.validation("Idempotency-Key header is required");
        }
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("orderId must be a UUID");
        }
        String requestId = MDC.get(CorrelationIdFilter.MDC_KEY);
        PaymentService.PayResult result = paymentService.pay(id, dto, idemKey, requestId);
        return ResponseEntity.status(result.status())
                .body(apiMapper.toPaymentResult(result.outcome(), result.order()));
    }
}
