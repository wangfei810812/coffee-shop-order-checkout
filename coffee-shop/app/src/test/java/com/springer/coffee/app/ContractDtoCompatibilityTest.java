package com.springer.coffee.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression guard for the contract-first migration: generated DTOs must serialise to
 * exactly the field set in the supplied openapi draft / reference fixtures. No extra
 * wire fields (line.nameSnapshot, order.version) are allowed, and every date-time must
 * stay in Instant.toString() format.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class ContractDtoCompatibilityTest {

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
    void createdOrderMatchesReferenceFixtureShape() throws Exception {
        JsonNode body = json(mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-create")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn());

        assertThat(body.has("version")).isFalse();
        assertThat(body.has("paidAt")).isTrue();
        assertThat(body.get("paidAt").isNull()).isTrue();
        assertInstant(body.get("createdAt").asText());
        assertThat(body.get("lines")).hasSize(2);
        for (JsonNode line : body.get("lines")) {
            assertLineShape(line);
        }
    }

    @Test
    void paymentReceiptAndOwnerQueueMatchReferenceFixtureShape() throws Exception {
        JsonNode created = json(mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-pay-create")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn());
        String id = created.get("id").asText();

        JsonNode paid = json(mockMvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "dto-compat-pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(paid.get("outcome").asText()).isEqualTo("APPROVED");
        assertThat(paid.get("order").get("status").asText()).isEqualTo("PAID");
        assertThat(paid.get("order").has("version")).isFalse();
        assertInstant(paid.get("order").get("paidAt").asText());
        for (JsonNode line : paid.get("order").get("lines")) {
            assertLineShape(line);
        }

        JsonNode receipt = json(mockMvc.perform(get("/api/v1/orders/" + id + "/receipt"))
                .andExpect(status().isOk()).andReturn());
        assertInstant(receipt.get("paidAt").asText());
        assertThat(receipt.get("paidAt").asText())
                .isEqualTo(paid.get("order").get("paidAt").asText());
        for (JsonNode line : receipt.get("lines")) {
            assertLineShape(line);
        }

        JsonNode queue = json(mockMvc.perform(get("/api/v1/owner/orders")
                        .header("Authorization", BASIC))
                .andExpect(status().isOk()).andReturn());
        assertThat(queue.get("orders")).hasSize(1);
        JsonNode ownerOrder = queue.get("orders").get(0);
        assertThat(ownerOrder.get("status").asText()).isEqualTo("PAID");
        assertThat(ownerOrder.has("version")).isFalse();
        assertInstant(ownerOrder.get("createdAt").asText());
        for (JsonNode line : ownerOrder.get("lines")) {
            assertLineShape(line);
        }
    }

    @Test
    void idempotencyReplayIsByteIdenticalThroughGeneratedDtos() throws Exception {
        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-replay")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-replay")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
    }

    private void assertLineShape(JsonNode line) {
        assertThat(line.has("name")).isTrue();
        assertThat(line.get("name").asText()).isNotBlank();
        assertThat(line.has("nameSnapshot")).isFalse();
    }

    private static void assertInstant(String value) {
        assertThat(Instant.parse(value).toString()).isEqualTo(value);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
