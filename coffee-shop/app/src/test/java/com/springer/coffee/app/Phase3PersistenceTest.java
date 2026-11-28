package com.springer.coffee.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.common.error.ApiException;
import com.springer.coffee.common.error.ApiErrorCode;
import com.springer.coffee.orders.repository.IdempotencyStore;
import com.springer.coffee.orders.repository.OrderRepository;
import com.springer.coffee.orders.service.CreateOrderService;
import com.springer.coffee.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 3 verification with a real (H2) database: persistence, exact field types,
 * idempotency, non-destructive decline, single-transition approval, and the last-item race.
 */
@SpringBootTest
@ActiveProfiles("local")
class Phase3PersistenceTest {

    @Autowired CreateOrderService createOrderService;
    @Autowired PaymentService paymentService;
    @Autowired OrderRepository orderRepository;
    @Autowired IdempotencyStore idempotencyStore;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private static final String CREATE_BODY =
            "{\"customerName\":\"Alex\",\"items\":["
                    + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                    + "{\"itemId\":\"croissant\",\"quantity\":1}]}";

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM order_line");
        jdbcTemplate.update("DELETE FROM orders");
        jdbcTemplate.update("UPDATE menu_item SET available_stock = CASE id "
                + "WHEN 'cappuccino' THEN 10 WHEN 'croissant' THEN 8 ELSE 12 END, version = 0");
    }

    private byte[] body(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private String orderJson(String result) {
        try {
            return objectMapper.readTree(result).toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private UUID orderId(String createResultJson) {
        try {
            return UUID.fromString(objectMapper.readTree(createResultJson).get("id").asText());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void create_persistsExactPriceSnapshotAndDoesNotTouchStock() {
        var result = createOrderService.create(body(CREATE_BODY), "create-snapshot-01", "req-1");
        assertThat(result.status()).isEqualTo(201);

        UUID id = orderId(result.orderJson());
        var order = orderRepository.findById(id).orElseThrow();
        assertThat(order.customerName()).isEqualTo("Alex");
        assertThat(order.subtotalMinor()).isEqualTo(1250L);
        assertThat(order.discountMinor()).isEqualTo(100L);
        assertThat(order.totalMinor()).isEqualTo(1150L);
        assertThat(order.version()).isZero();
        assertThat(order.paidAt()).isNull();
        assertThat(order.lines()).hasSize(2);

        Integer cappuccinoStock = jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class);
        assertThat(cappuccinoStock).isEqualTo(10);
        Integer croissantStock = jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='croissant'", Integer.class);
        assertThat(croissantStock).isEqualTo(8);
    }

    @Test
    void duplicateCreateSameKeyReplaysOriginalResponse() {
        var first = createOrderService.create(body(CREATE_BODY), "create-dup-01", "req-1");
        var second = createOrderService.create(body(CREATE_BODY), "create-dup-01", "req-2");

        assertThat(second.orderJson()).isEqualTo(first.orderJson());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record "
                + "WHERE scope='CREATE'", Integer.class)).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentPayloadConflictsAndOriginalOrderUnchanged() {
        var first = createOrderService.create(body(CREATE_BODY), "create-conflict-01", "req-1");
        String different = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":3}]}";

        assertThatThrownBy(() -> createOrderService.create(body(different), "create-conflict-01", "req-2"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).errorCode())
                        .isEqualTo(ApiErrorCode.IDEMPOTENCY_KEY_REUSED));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        var order = orderRepository.findById(orderId(first.orderJson())).orElseThrow();
        assertThat(order.lines().get(0).quantity()).isEqualTo(2);
    }

    @Test
    void invalidCreateLeavesNoOrderAndNoSuccessCommand() {
        String bad = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":21}]}";
        assertThatThrownBy(() -> createOrderService.create(body(bad), "create-invalid-01", "req-1"))
                .isInstanceOf(ApiException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class)).isZero();
    }

    @Test
    void declinedPaymentIsNonDestructive() {
        UUID id = orderId(createOrderService.create(body(CREATE_BODY), "pay-decline-order", "req-1").orderJson());
        String decline = "{\"outcome\":\"DECLINE\"}";
        var result = paymentService.pay(id, body(decline), "pay-decline-01", "req-2");

        assertThat(result.resultJson()).contains("\"outcome\":\"DECLINED\"");
        var order = orderRepository.findById(id).orElseThrow();
        assertThat(order.status().name()).isEqualTo("PENDING_PAYMENT");
        assertThat(order.version()).isZero();
        assertThat(order.paidAt()).isNull();
        assertThat(stock("cappuccino")).isEqualTo(10);
        assertThat(stock("croissant")).isEqualTo(8);
        assertThat(idempotencyStore.find("PAY", "pay-decline-01")).isPresent();
    }

    @Test
    void approvedPaymentDeductsExactlyOnceEvenWithDifferentRetryKeys() {
        UUID id = orderId(createOrderService.create(body(CREATE_BODY), "pay-approve-order", "req-1").orderJson());
        String approve = "{\"outcome\":\"APPROVE\"}";

        var first = paymentService.pay(id, body(approve), "pay-approve-01", "req-2");
        assertThat(first.resultJson()).contains("\"outcome\":\"APPROVED\"");
        assertThat(stock("cappuccino")).isEqualTo(8);
        assertThat(stock("croissant")).isEqualTo(7);

        var retrySameKey = paymentService.pay(id, body(approve), "pay-approve-01", "req-3");
        assertThat(retrySameKey.resultJson()).isEqualTo(first.resultJson());

        var retryDifferentKey = paymentService.pay(id, body(approve), "pay-approve-02", "req-4");
        assertThat(retryDifferentKey.resultJson()).contains("\"outcome\":\"APPROVED\"");

        // Late DECLINE with yet another key must not roll back PAID.
        var lateDecline = paymentService.pay(id, body("{\"outcome\":\"DECLINE\"}"), "pay-approve-03", "req-5");
        assertThat(lateDecline.resultJson()).contains("\"outcome\":\"APPROVED\"");

        var order = orderRepository.findById(id).orElseThrow();
        assertThat(order.status().name()).isEqualTo("PAID");
        assertThat(order.version()).isEqualTo(1);
        assertThat(order.paidAt()).isNotNull();
        assertThat(stock("cappuccino")).isEqualTo(8);
        assertThat(stock("croissant")).isEqualTo(7);
    }

    @Test
    void lastItemRace_allowsAtMostOneWinnerAndNeverNegativeStock() throws Exception {
        jdbcTemplate.update("UPDATE menu_item SET available_stock = 1 WHERE id='cookie'");
        String oneCookie = "{\"customerName\":\"A\",\"items\":[{\"itemId\":\"cookie\",\"quantity\":1}]}";
        UUID idA = orderId(createOrderService.create(body(oneCookie), "race-create-a", "req-a").orderJson());
        UUID idB = orderId(createOrderService.create(body(oneCookie), "race-create-b", "req-b").orderJson());
        String approve = "{\"outcome\":\"APPROVE\"}";

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (UUID id : List.of(idA, idB)) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    paymentService.pay(id, body(approve), "race-pay-" + id, "req-" + id);
                    return "APPROVED";
                } catch (ApiException e) {
                    return e.errorCode().code();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : futures) {
            outcomes.add(f.get(20, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertThat(outcomes).containsExactlyInAnyOrder("APPROVED", "INSUFFICIENT_STOCK");
        assertThat(stock("cookie")).isZero();
        assertThat(orderRepository.findById(idA).orElseThrow().status().name()).isNotEqualTo(
                orderRepository.findById(idB).orElseThrow().status().name());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE status='PAID'", Integer.class)).isEqualTo(1);
    }

    @Test
    void paidQueueIsSortedByPaidAtThenOrderNumber() {
        UUID a = orderId(createOrderService.create(body(CREATE_BODY), "queue-create-a", "req-a").orderJson());
        UUID b = orderId(createOrderService.create(body(CREATE_BODY), "queue-create-b", "req-b").orderJson());
        paymentService.pay(a, body("{\"outcome\":\"APPROVE\"}"), "queue-pay-a", "req-c");
        paymentService.pay(b, body("{\"outcome\":\"APPROVE\"}"), "queue-pay-b", "req-d");

        List<com.springer.coffee.orders.domain.Order> queue = orderRepository.findPaidQueue();
        assertThat(queue).hasSize(2);
        // Both paidAt values are distinct Instants; ordering must be ascending.
        assertThat(queue.get(0).paidAt()).isBeforeOrEqualTo(queue.get(1).paidAt());
        if (queue.get(0).paidAt().equals(queue.get(1).paidAt())) {
            assertThat(queue.get(0).orderNumber()).isLessThan(queue.get(1).orderNumber());
        }
    }

    private int stock(String itemId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id=?", Integer.class, itemId);
        return value == null ? -1 : value;
    }
}
