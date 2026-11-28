package com.springer.coffee.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.orders.service.CreateOrderService;
import com.springer.coffee.payment.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real PostgreSQL verification via Testcontainers. Skipped automatically when Docker is
 * unavailable; the H2 PostgreSQL-mode suite is the local fallback.
 *
 * <p>This test exercises the exact SQL used in production, including the dialect-specific
 * nextval() order-number allocation and SELECT ... FOR UPDATE on a real Postgres engine.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class PostgresIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:15-alpine")
                    .withDatabaseName("coffee")
                    .withUsername("coffee")
                    .withPassword("coffee");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("coffee.sql.next-order-number", () -> "SELECT nextval('order_number_seq')");
        registry.add("coffee.profile", () -> "testcontainers");
    }

    @Autowired CreateOrderService createOrderService;
    @Autowired PaymentService paymentService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private byte[] body(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void createAndApproveOnRealPostgres() throws Exception {
        String createBody = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
        var created = createOrderService.create(body(createBody), "pg-create-001", "req-pg-1");
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.orderJson()).contains("\"totalMinor\":1150");

        UUID id = UUID.fromString(objectMapper.readTree(created.orderJson()).get("id").asText());
        var paid = paymentService.pay(id, body("{\"outcome\":\"APPROVE\"}"), "pg-pay-001", "req-pg-2");
        assertThat(paid.resultJson()).contains("\"outcome\":\"APPROVED\"");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT available_stock FROM menu_item WHERE id='cappuccino'", Integer.class)).isEqualTo(8);

        Integer paidCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE status='PAID' AND paid_at IS NOT NULL", Integer.class);
        assertThat(paidCount).isEqualTo(1);
    }
}
