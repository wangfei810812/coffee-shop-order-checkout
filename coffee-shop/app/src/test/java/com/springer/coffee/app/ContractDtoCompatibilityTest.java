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
 * Regression guard for the codegen migration: the generated DTOs must serialise to the
 * exact field set the shipped client bundles consume. In particular the two legacy
 * aliases (line.nameSnapshot and order.version) must remain populated, and every
 * date-time must stay in Instant.toString() format.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class ContractDtoCompatibilityTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    private static final String CREATE_BODY =
            "{\"customerName\":\"Alex\",\"items\":["
                    + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                    + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
    private static final String BASIC =
            "Basic " + Base64.getEncoder().encodeToString(
                    "owner:demo-pass-2026".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM idempotency_record");
        jdbc.update("DELETE FROM order_line");
        jdbc.update("DELETE FROM orders");
        jdbc.update("UPDATE menu_item SET available_stock = CASE id "
                + "WHEN 'cappuccino' THEN 10 WHEN 'croissant' THEN 8 ELSE 12 END, version = 0");
    }

    @Test
    void createdOrderKeepsLegacyAliasesAndInstantFormat() throws Exception {
        JsonNode body = json(mvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-create")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn());

        assertThat(body.has("version")).isTrue();
        assertThat(body.get("version").asInt()).isZero();
        assertThat(body.has("paidAt")).isTrue();
        assertThat(body.get("paidAt").isNull()).isTrue();
        assertInstant(body.get("createdAt").asText());
        assertThat(body.get("lines")).hasSize(2);
        for (JsonNode line : body.get("lines")) {
            assertLineAliases(line);
        }
    }

    @Test
    void paymentReceiptAndOwnerQueueKeepTheSameFieldSet() throws Exception {
        JsonNode created = json(mvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-pay-create")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn());
        String id = created.get("id").asText();

        JsonNode paid = json(mvc.perform(post("/api/v1/orders/" + id + "/payments/mock")
                        .header("Idempotency-Key", "dto-compat-pay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(paid.get("outcome").asText()).isEqualTo("APPROVED");
        assertThat(paid.get("order").get("version").asInt()).isEqualTo(1);
        assertInstant(paid.get("order").get("paidAt").asText());
        for (JsonNode line : paid.get("order").get("lines")) {
            assertLineAliases(line);
        }

        JsonNode receipt = json(mvc.perform(get("/api/v1/orders/" + id + "/receipt"))
                .andExpect(status().isOk()).andReturn());
        assertInstant(receipt.get("paidAt").asText());
        assertThat(receipt.get("paidAt").asText())
                .isEqualTo(paid.get("order").get("paidAt").asText());
        for (JsonNode line : receipt.get("lines")) {
            assertLineAliases(line);
        }

        JsonNode queue = json(mvc.perform(get("/api/v1/owner/orders")
                        .header("Authorization", BASIC))
                .andExpect(status().isOk()).andReturn());
        assertThat(queue.get("orders")).hasSize(1);
        JsonNode ownerOrder = queue.get("orders").get(0);
        assertThat(ownerOrder.get("version").asInt()).isEqualTo(1);
        assertInstant(ownerOrder.get("createdAt").asText());
        for (JsonNode line : ownerOrder.get("lines")) {
            assertLineAliases(line);
        }
    }

    @Test
    void idempotencyReplayIsByteIdenticalThroughGeneratedDtos() throws Exception {
        MvcResult first = mvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-replay")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        MvcResult second = mvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "dto-compat-replay")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isCreated()).andReturn();
        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
    }

    private void assertLineAliases(JsonNode line) {
        assertThat(line.has("name")).isTrue();
        assertThat(line.has("nameSnapshot")).isTrue();
        assertThat(line.get("name").asText()).isEqualTo(line.get("nameSnapshot").asText());
        assertThat(line.get("name").asText()).isNotBlank();
    }

    private static void assertInstant(String value) {
        assertThat(Instant.parse(value).toString()).isEqualTo(value);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }
}
