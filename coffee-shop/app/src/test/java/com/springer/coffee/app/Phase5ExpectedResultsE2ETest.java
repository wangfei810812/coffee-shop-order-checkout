package com.springer.coffee.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 5: executes the 11 expected results from docs/phase0/07-expected-results.md against a
 * REAL HTTP server (random port), verifying persisted state through a separate JdbcTemplate path.
 *
 * <p>This is the "independent regression" layer: HTTP responses alone cannot prove
 * that inventory or version were updated exactly once, so every case closes with a DB assertion.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class Phase5ExpectedResultsE2ETest {

    @LocalServerPort int port;
    @Autowired TestRestTemplate testRestTemplate;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private static final String CREATE_BODY =
            "{\"customerName\":\"Alex\",\"items\":["
                    + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                    + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
    private static final String BASIC = "Basic " + Base64.getEncoder().encodeToString(
            "owner:demo-pass-2026".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM order_line");
        jdbcTemplate.update("DELETE FROM orders");
        jdbcTemplate.update("UPDATE menu_item SET available_stock = CASE id "
                + "WHEN 'cappuccino' THEN 10 WHEN 'croissant' THEN 8 ELSE 12 END, version = 0");
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private HttpHeaders headers(String key) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            h.set("Idempotency-Key", key);
        }
        return h;
    }

    private ResponseEntity<String> post(String path, String key, String body) {
        return testRestTemplate.exchange(url(path), HttpMethod.POST,
                new HttpEntity<>(body, headers(key)), String.class);
    }

    private ResponseEntity<String> get(String path, String auth) {
        HttpHeaders h = new HttpHeaders();
        if (auth != null) {
            h.set("Authorization", auth);
        }
        return testRestTemplate.exchange(url(path), HttpMethod.GET, new HttpEntity<>(h), String.class);
    }

    private JsonNode json(ResponseEntity<String> response) throws Exception {
        return objectMapper.readTree(response.getBody());
    }

    private String createOrder(String key) throws Exception {
        ResponseEntity<String> r = post("/api/v1/orders", key, CREATE_BODY);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return json(r).get("id").asText();
    }

    // O01 - pricing example, exact integer minor units and no stock movement
    @Test
    void O01_pricingExample() throws Exception {
        ResponseEntity<String> r = post("/api/v1/orders", "pricing-case-01", CREATE_BODY);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = json(r);
        assertThat(body.get("subtotalMinor").asLong()).isEqualTo(1250L);
        assertThat(body.get("discountMinor").asLong()).isEqualTo(100L);
        assertThat(body.get("totalMinor").asLong()).isEqualTo(1150L);
        assertThat(body.get("currency").asText()).isEqualTo("USD");
        assertThat(body.get("status").asText()).isEqualTo("PENDING_PAYMENT");
        assertThat(body.get("paidAt").isNull()).isTrue();
        assertThat(body.get("lines").size()).isEqualTo(2);
        assertThat(body.get("lines").get(0).get("lineTotalMinor").asLong()).isEqualTo(900L);
        assertThat(body.get("lines").get(1).get("lineTotalMinor").asLong()).isEqualTo(350L);
        // independent DB: snapshot persisted, stock untouched
        assertThat(jdbcTemplate.queryForObject(
                "SELECT subtotal_minor FROM orders WHERE id=?", Long.class,
                body.get("id").asText())).isEqualTo(1250L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class)).isEqualTo(10);
        // money fields typeof integer, never string
        assertThat(body.get("totalMinor").isIntegralNumber()).isTrue();

        // ADR-004: catalogue price change must not alter this order
        jdbcTemplate.update("UPDATE menu_item SET price_minor=999 WHERE id='cappuccino'");
        JsonNode after = json(get("/api/v1/orders/" + body.get("id").asText(), null));
        assertThat(after.get("totalMinor").asLong()).isEqualTo(1150L);
        assertThat(after.get("lines").get(0).get("unitPriceMinor").asLong()).isEqualTo(450L);
        jdbcTemplate.update("UPDATE menu_item SET price_minor=450 WHERE id='cappuccino'");
    }

    // O02 - invalid quantity / item -> 4xx, no persisted order, no side effect
    @Test
    void O02_invalidQuantityAndItem() throws Exception {
        ResponseEntity<String> qty = post("/api/v1/orders", "invalid-qty-01",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":21}]}");
        assertThat(qty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(qty).get("code").asText()).isEqualTo("VALIDATION_ERROR");

        ResponseEntity<String> item = post("/api/v1/orders", "invalid-item-01",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"latte\",\"quantity\":1}]}");
        assertThat(item.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(json(item).get("code").asText()).isEqualTo("UNSUPPORTED_ITEM");

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class)).isZero();
    }

    // O03 - duplicate create / same key -> one order, original response replayed
    @Test
    void O03_duplicateCreateSameKey() throws Exception {
        ResponseEntity<String> first = post("/api/v1/orders", "idem-same-01", CREATE_BODY);
        String semanticSame = "{\"items\":[{\"quantity\":1,\"itemId\":\"croissant\"},"
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}],\"customerName\":\"Alex\"}";
        ResponseEntity<String> second = post("/api/v1/orders", "idem-same-01", semanticSame);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_line", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE scope='CREATE' AND idem_key='idem-same-01'",
                Integer.class)).isEqualTo(1);
    }

    // O04 - same key / different payload -> conflict, original unchanged
    @Test
    void O04_duplicateKeyDifferentPayload() throws Exception {
        ResponseEntity<String> first = post("/api/v1/orders", "idem-conflict-01", CREATE_BODY);
        ResponseEntity<String> second = post("/api/v1/orders", "idem-conflict-01",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":3}]}");
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(second).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        JsonNode original = json(get("/api/v1/orders/" + json(first).get("id").asText(), null));
        assertThat(original.get("lines").get(0).get("quantity").asInt()).isEqualTo(2);
    }

    /**
     * Phase0/05: identity is the canonical JSON, never the request bytes. A retry that differs
     * only in whitespace and key order must replay — the canonicalizer sorts keys after parsing
     * the DTO projection, so formatting cannot reach the hash. O03 covers reordering; this
     * covers the byte-level half of the same claim.
     */
    @Test
    void semanticEquivalenceIgnoresFormatting() throws Exception {
        String prettyPrinted = """
                {
                  "items": [
                    { "quantity": 1, "itemId": "croissant" },
                    { "itemId": "cappuccino", "quantity": 2 }
                  ],
                  "customerName": "Alex"
                }
                """;
        ResponseEntity<String> first = post("/api/v1/orders", "idem-format-01", CREATE_BODY);
        ResponseEntity<String> retry = post("/api/v1/orders", "idem-format-01", prettyPrinted);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE scope='CREATE' AND idem_key='idem-format-01'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * The negative half of the same rule: sorting cart lines by (itemId, quantity) must keep each
     * quantity attached to its own item. Swapping the two quantities is a different cart, so the
     * same key must conflict instead of replaying. A canonicalizer that sorted item ids and
     * quantities as independent lists would pass every positive test and fail only here.
     */
    @Test
    void swappingQuantitiesBetweenItemsIsAConflict() throws Exception {
        String swapped = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":1},"
                + "{\"itemId\":\"croissant\",\"quantity\":2}]}";

        ResponseEntity<String> first = post("/api/v1/orders", "idem-swap-01", CREATE_BODY);
        ResponseEntity<String> conflict = post("/api/v1/orders", "idem-swap-01", swapped);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(conflict).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        // The original order is untouched: one order, cappuccino still at 2.
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT quantity FROM order_line WHERE item_id='cappuccino'", Integer.class)).isEqualTo(2);
    }

    // docs/phase0/05 step 5: undeclared fields are not part of semantic identity. Binding drops
    // them, so the DTO projection (the hash input) never contains them.
    @Test
    void undeclaredFieldsDoNotChangeIdempotencyIdentity() throws Exception {
        String firstBody = "{\"customerName\":\"Alex\",\"clientTrace\":\"a\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2,\"note\":\"first\"},"
                + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
        String retryBody = "{\"items\":[{\"quantity\":1,\"itemId\":\"croissant\"},"
                + "{\"note\":\"second\",\"quantity\":2,\"itemId\":\"cappuccino\"}],"
                + "\"clientTrace\":\"b\",\"customerName\":\"Alex\"}";

        ResponseEntity<String> first = post("/api/v1/orders", "idem-unknown-01", firstBody);
        ResponseEntity<String> retry = post("/api/v1/orders", "idem-unknown-01", retryBody);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record "
                        + "WHERE scope='CREATE' AND idem_key='idem-unknown-01'",
                Integer.class)).isEqualTo(1);
    }

    // O05 - declined payment: pending, stock unchanged, receipt unavailable
    @Test
    void O05_declinedPayment() throws Exception {
        String id = createOrder("decline-case-01");
        ResponseEntity<String> r = post("/api/v1/orders/" + id + "/payments/mock",
                "decline-pay-01", "{\"outcome\":\"DECLINE\"}");
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(r).get("outcome").asText()).isEqualTo("DECLINED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id=?", String.class, id))
                .isEqualTo("PENDING_PAYMENT");
        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id=?", Integer.class, id)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class)).isEqualTo(10);
        assertThat(get("/api/v1/orders/" + id + "/receipt", null).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    // O06 - successful payment + same/different key retries + late DECLINE
    @Test
    void O06_successfulPaymentAndRetry() throws Exception {
        String id = createOrder("pay-success-order");
        String approve = "{\"outcome\":\"APPROVE\"}";
        ResponseEntity<String> first = post("/api/v1/orders/" + id + "/payments/mock", "pay-success-01", approve);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(first).get("outcome").asText()).isEqualTo("APPROVED");
        String paidAt = json(first).get("order").get("paidAt").asText();

        ResponseEntity<String> same = post("/api/v1/orders/" + id + "/payments/mock", "pay-success-01", approve);
        assertThat(same.getBody()).isEqualTo(first.getBody());
        ResponseEntity<String> other = post("/api/v1/orders/" + id + "/payments/mock", "pay-success-02", approve);
        assertThat(json(other).get("outcome").asText()).isEqualTo("APPROVED");
        ResponseEntity<String> late = post("/api/v1/orders/" + id + "/payments/mock",
                "pay-success-03", "{\"outcome\":\"DECLINED\"}");
        // DECLINED is not a valid enum -> 400; use DECLINE below to test the true late case
        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ResponseEntity<String> lateDecline = post("/api/v1/orders/" + id + "/payments/mock",
                "pay-success-04", "{\"outcome\":\"DECLINE\"}");
        assertThat(json(lateDecline).get("outcome").asText()).isEqualTo("APPROVED");

        // independent DB: exactly one transition and one decrement
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id=?", String.class, id)).isEqualTo("PAID");
        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id=?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT paid_at FROM orders WHERE id=?", java.sql.Timestamp.class, id)
                .toInstant().toString()).isEqualTo(paidAt);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class)).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='croissant'", Integer.class)).isEqualTo(7);
        // receipt now available
        assertThat(get("/api/v1/orders/" + id + "/receipt", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // O07 - last-item race: use DB to set contested stock, two concurrent HTTP approvals
    @Test
    void O07_lastItemRace() throws Exception {
        jdbcTemplate.update("UPDATE menu_item SET available_stock=1 WHERE id='cookie'");
        String one = "{\"customerName\":\"A\",\"items\":[{\"itemId\":\"cookie\",\"quantity\":1}]}";
        String a2 = json(post("/api/v1/orders", "race-create-a2", one)).get("id").asText();
        String b2 = json(post("/api/v1/orders", "race-create-b2", one)).get("id").asText();

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
        for (String id : java.util.List.of(a2, b2)) {
            futures.add(pool.submit(() -> {
                start.await();
                return post("/api/v1/orders/" + id + "/payments/mock", "race-pay-" + id,
                        "{\"outcome\":\"APPROVE\"}").getStatusCodeValue();
            }));
        }
        start.countDown();
        java.util.List<Integer> codes = new java.util.ArrayList<>();
        for (var f : futures) {
            codes.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cookie'", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE status='PAID'", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT MIN(available_stock) FROM menu_item", Integer.class)).isGreaterThanOrEqualTo(0);
    }

    // O08 - owner queue: unauthenticated 401, deterministic order, status filter
    @Test
    void O08_ownerQueueAndAccess() throws Exception {
        assertThat(get("/api/v1/owner/orders", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/v1/owner/orders", BASIC).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/v1/owner/orders?status=PENDING_PAYMENT", BASIC).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        String a = createOrder("queue-order-a");
        String b = createOrder("queue-order-b");
        post("/api/v1/orders/" + a + "/payments/mock", "queue-pay-a", "{\"outcome\":\"APPROVE\"}");
        post("/api/v1/orders/" + b + "/payments/mock", "queue-pay-b", "{\"outcome\":\"APPROVE\"}");

        JsonNode queue = json(get("/api/v1/owner/orders", BASIC));
        assertThat(queue.get("orders").size()).isEqualTo(2);
        String num0 = queue.get("orders").get(0).get("orderNumber").asText();
        String num1 = queue.get("orders").get(1).get("orderNumber").asText();
        assertThat(num0.compareTo(num1)).isLessThanOrEqualTo(0);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE status='PAID'", Integer.class)).isEqualTo(2);
    }

    // O09 - unpaid receipt (covered in O05 but asserted standalone in the expected-result register)
    @Test
    void O09_unpaidReceipt() throws Exception {
        String id = createOrder("unpaid-receipt-order");
        ResponseEntity<String> r = get("/api/v1/orders/" + id + "/receipt", null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(r).get("code").asText()).isEqualTo("ORDER_NOT_PAID");
    }

    // O10 - payment same key different outcome -> conflict, paid state intact
    @Test
    void O10_paymentKeyConflict() throws Exception {
        String id = createOrder("pay-conflict-order");
        post("/api/v1/orders/" + id + "/payments/mock", "pay-conflict-01", "{\"outcome\":\"APPROVE\"}");
        ResponseEntity<String> conflict = post("/api/v1/orders/" + id + "/payments/mock",
                "pay-conflict-01", "{\"outcome\":\"DECLINE\"}");
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(conflict).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id=?", String.class, id)).isEqualTo("PAID");
        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id=?", Integer.class, id)).isEqualTo(1);
    }

    // O11 - advisory stock shortage at creation -> 409, no order, no stock movement
    @Test
    void O11_createTimeStockShortage() throws Exception {
        jdbcTemplate.update("UPDATE menu_item SET available_stock=1 WHERE id='cappuccino'");
        ResponseEntity<String> r = post("/api/v1/orders", "create-shortage-01", CREATE_BODY);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(r).get("code").asText()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class)).isEqualTo(1);
    }

    @Test
    void contract_shapeOfEveryErrorFollowsApiErrorSchema() throws Exception {
        ResponseEntity<String> r = get("/api/v1/orders/" + UUID.randomUUID(), null);
        JsonNode body = json(r);
        assertThat(body.has("code")).isTrue();
        assertThat(body.has("message")).isTrue();
        assertThat(body.get("code").isTextual()).isTrue();
        assertThat(body.get("message").isTextual()).isTrue();
    }
}
