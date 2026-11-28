package com.springer.coffee.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.app.web.filter.CorrelationIdFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Phase 4 verification: all six endpoints through real HTTP dispatch with error mapping. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class Phase4ApiTest {

    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private static final String CREATE_BODY =
            "{\"customerName\":\"Alex\",\"items\":["
                    + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                    + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
    private static final String BASIC =
            "Basic " + Base64.getEncoder().encodeToString(
                    "owner:demo-pass-2026".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM order_line");
        jdbcTemplate.update("DELETE FROM orders");
        jdbcTemplate.update("UPDATE menu_item SET available_stock = CASE id "
                + "WHEN 'cappuccino' THEN 10 WHEN 'croissant' THEN 8 ELSE 12 END, version = 0");
    }

    @Test
    void menuReturnsSegmentedItemsAndActiveOffers() throws Exception {
        mockMvc.perform(get("/api/v1/menu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.categories.length()").value(2))
                .andExpect(jsonPath("$.comboOffers.length()").value(1))
                .andExpect(jsonPath("$.comboOffers[0].bundlePriceMinor").value(700));
    }

    @Test
    void menuCategoryNamesComeFromTheDatabaseNotFromCode() throws Exception {
        // Regression guard: the controller used to map category ids to names with a switch.
        // Renaming the row must be visible immediately, with no code change or redeploy.
        jdbcTemplate.update("UPDATE category SET name = 'Pastries' WHERE id = 'bakery'");
        try {
            mockMvc.perform(get("/api/v1/menu"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.categories[0].id").value("bakery"))
                    .andExpect(jsonPath("$.categories[0].name").value("Pastries"))
                    .andExpect(jsonPath("$.categories[1].name").value("Beverages"));
        } finally {
            jdbcTemplate.update("UPDATE category SET name = 'Bakery' WHERE id = 'bakery'");
        }
    }

    @Test
    void createReturns201WithExactPricingAndCorrelationHeader() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-create-001")
                        .header("X-Request-Id", "corr-test-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Request-Id", "corr-test-001"))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.subtotalMinor").value(1250))
                .andExpect(jsonPath("$.discountMinor").value(100))
                .andExpect(jsonPath("$.totalMinor").value(1150))
                .andExpect(jsonPath("$.paidAt").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void createWithoutIdempotencyKeyIs400() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
    }

    @Test
    void contractConstraintsAreEnforcedByGeneratedDto() throws Exception {
        String longName = "A".repeat(81);
        String[] badBodies = {
                "{\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":1}]}",
                "{\"customerName\":\"" + longName + "\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":1}]}",
                "{\"customerName\":\"Alex\",\"items\":[]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"quantity\":1}]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":0}]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":21}]}",
                "{\"customerName\":\"   \",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":1}]}",
                // All-whitespace passes minLength: 1, so this one is stopped by parseDraft.
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"   \",\"quantity\":1}]}"
        };
        for (int i = 0; i < badBodies.length; i++) {
            mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", "contract-violation-" + i)
                            .contentType(MediaType.APPLICATION_JSON).content(badBodies[i]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
    }

    /**
     * Bean Validation runs at the web edge, before the controller body executes, so a rejected
     * request never reaches the idempotency store: the key survives and can still be used.
     */
    @Test
    void rejectedBodyDoesNotConsumeTheIdempotencyKey() throws Exception {
        String invalid = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":0}]}";
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "rejected-then-retry")
                        .contentType(MediaType.APPLICATION_JSON).content(invalid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class))
                .isZero();

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "rejected-then-retry")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
    }

    /**
     * The contract declares {@code quantity: integer}. Jackson would otherwise truncate
     * {@code 2.5} to 2 and parse {@code "2"}; both must fail while binding, before Bean
     * Validation (which only sees the coerced value) and before any idempotency record.
     */
    @Test
    void nonIntegerQuantityIsRejectedAtBinding() throws Exception {
        String[] bodies = {
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2.5}]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":1.0}]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":\"2\"}]}",
                "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":true}]}"
        };
        for (int i = 0; i < bodies.length; i++) {
            mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", "coerced-quantity-" + i)
                            .contentType(MediaType.APPLICATION_JSON).content(bodies[i]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
    }

    @Test
    void invalidPaymentOutcomeIs400() throws Exception {
        String id = createOrder("api-pay-invalid-order");
        String[] bodies = {
                "{}",
                "{\"outcome\":\"FOO\"}",
                "{\"outcome\":\"APPROVED\"}",
                "{\"outcome\":null}"
        };
        for (int i = 0; i < bodies.length; i++) {
            mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                            .header("Idempotency-Key", "api-pay-invalid-" + i)
                            .contentType(MediaType.APPLICATION_JSON).content(bodies[i]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE scope='PAY'", Integer.class))
                .isZero();
    }

    /**
     * docs/phase0/01-contract-matrix.md line 56 requires a 400 for an out-of-range key length. The
     * controller only checks presence, so the bound itself lives in the service; without this
     * test the 7..127 boundary could drift unnoticed.
     */
    @Test
    void idempotencyKeyLengthBoundsAreEnforced() throws Exception {
        for (String key : new String[]{"1234567", "k".repeat(129)}) {
            mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "12345678")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated());
    }

    /**
     * A rejection the framework raises before any handler runs (unsupported media type) is not
     * an unexpected server error: it must keep its own status and must not be logged as 5xx.
     */
    @Test
    void unsupportedMediaTypeIsNotReportedAs500() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "media-type-001")
                        .contentType(MediaType.TEXT_PLAIN).content("not json"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    /** Same rule for the method-level rejection: 405 stays 405. */
    @Test
    void unsupportedMethodIsNotReportedAs500() throws Exception {
        mockMvc.perform(put("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    /**
     * The PAY hash covers the declared field set too: an undeclared field on the retry is
     * dropped by binding, so the request replays instead of conflicting.
     */
    @Test
    void paymentReplayIgnoresUndeclaredFields() throws Exception {
        String id = createOrder("api-pay-unknown-order");
        String first = "{\"outcome\":\"DECLINE\"}";
        String retry = "{\"note\":\"client trace\",\"outcome\":\"DECLINE\"}";

        MvcResult firstResult = mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "api-pay-unknown")
                        .contentType(MediaType.APPLICATION_JSON).content(first))
                .andExpect(status().isOk()).andReturn();
        MvcResult retryResult = mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "api-pay-unknown")
                        .contentType(MediaType.APPLICATION_JSON).content(retry))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DECLINED")).andReturn();

        assertThat(retryResult.getResponse().getContentAsString())
                .isEqualTo(firstResult.getResponse().getContentAsString());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE scope='PAY'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void invalidItemIs422WithStableCode() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-invalid-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"latte\",\"quantity\":1}]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_ITEM"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
    }

    @Test
    void fullHappyPathThroughHttp() throws Exception {
        String id = createOrder("api-happy-001");

        mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "api-pay-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"))
                .andExpect(jsonPath("$.order.status").value("PAID"))
                .andExpect(jsonPath("$.order.paidAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/orders/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));

        mockMvc.perform(get("/api/v1/orders/" + id + "/receipt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderNumber").isNotEmpty())
                .andExpect(jsonPath("$.paidAt").isNotEmpty())
                .andExpect(jsonPath("$.totalMinor").value(1150));

        mockMvc.perform(get("/api/v1/owner/orders").header("Authorization", BASIC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(1));
    }

    @Test
    void unpaidReceiptIs409() throws Exception {
        String id = createOrder("api-receipt-001");
        mockMvc.perform(get("/api/v1/orders/" + id + "/receipt"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_PAID"));
    }

    @Test
    void missingOrderIs404() throws Exception {
        mockMvc.perform(get("/api/v1/orders/00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }

    /**
     * The three endpoints that take {@code {orderId}} now share one parser, so a malformed id
     * must produce the same 400 on all of them rather than differ per controller. The PAY
     * assertion also proves the rejected path writes no idempotency record.
     */
    @Test
    void malformedOrderIdIs400OnEveryEndpoint() throws Exception {
        String badId = "not-a-uuid";
        mockMvc.perform(get("/api/v1/orders/" + badId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orders/" + badId + "/payments/mock")
                        .header("Idempotency-Key", "bad-id-pay-001")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/orders/" + badId + "/receipt"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE scope='PAY'", Integer.class)).isZero();
    }

    @Test
    void ownerEndpointRequiresAuthWithChallengeHeader() throws Exception {
        mockMvc.perform(get("/api/v1/owner/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/owner/orders").header("Authorization",
                        "Basic " + Base64.getEncoder().encodeToString(
                                "owner:wrong".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void customerCannotUseOwnerQueryParameterTrick() throws Exception {
        mockMvc.perform(get("/api/v1/owner/orders?status=PENDING_PAYMENT")
                        .header("Authorization", BASIC))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void declinedPaymentKeepsOrderPending() throws Exception {
        String id = createOrder("api-decline-001");
        mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "api-decline-pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"DECLINE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DECLINED"))
                .andExpect(jsonPath("$.order.status").value("PENDING_PAYMENT"));
        mockMvc.perform(get("/api/v1/orders/" + id + "/receipt"))
                .andExpect(status().isConflict());
    }

    @Test
    void duplicateCreateReplaysSameBody() throws Exception {
        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-dup-001")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-dup-001")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentPayloadIs409() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-conflict-001")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "api-conflict-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cookie\",\"quantity\":1}]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
    }

    /**
     * The controller reads the correlation id out of MDC and hands it to the service, which stores
     * it on the idempotency record. Nothing asserted that hand-off before: a wrong MDC key only
     * trips the {@code NOT NULL} column, and a read with a default would not fail at all. This is
     * the exact line the package split touched, so it is pinned at the wire level.
     */
    @Test
    void correlationIdReachesTheIdempotencyRecordOnCreate() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "trace-create-001")
                        .header(CorrelationIdFilter.HEADER, "trace-fixed-create")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string(CorrelationIdFilter.HEADER, "trace-fixed-create"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT request_id FROM idempotency_record WHERE idem_key = 'trace-create-001'",
                String.class)).isEqualTo("trace-fixed-create");
    }

    /** Same hand-off on the payment path, which reads MDC in a separate controller method. */
    @Test
    void correlationIdReachesTheIdempotencyRecordOnPayment() throws Exception {
        String id = createOrder("trace-pay-order");

        mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "trace-pay-001")
                        .header(CorrelationIdFilter.HEADER, "trace-fixed-pay")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT request_id FROM idempotency_record WHERE idem_key = 'trace-pay-001'",
                String.class)).isEqualTo("trace-fixed-pay");
    }

    private String createOrder(String key) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return node.get("id").asText();
    }
}
