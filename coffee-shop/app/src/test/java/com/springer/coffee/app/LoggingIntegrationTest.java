package com.springer.coffee.app;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.springer.coffee.app.web.filter.CorrelationIdFilter;
import com.springer.coffee.app.web.filter.RequestLoggingFilter;
import com.springer.coffee.app.web.handler.ApiExceptionHandler;
import com.springer.coffee.common.logging.MdcContext;
import com.springer.coffee.orders.service.CreateOrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies that logging is not just configured but carries the right trace context. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class LoggingIntegrationTest {

    private static final String CREATE_BODY =
            "{\"customerName\":\"Alex\",\"items\":["
                    + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                    + "{\"itemId\":\"croissant\",\"quantity\":1}]}";

    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbcTemplate;

    private final List<AppenderAttachment> attachments = new ArrayList<>();

    @BeforeEach
    void reset() {
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM order_line");
        jdbcTemplate.update("DELETE FROM orders");
        jdbcTemplate.update("UPDATE menu_item SET available_stock = CASE id "
                + "WHEN 'cappuccino' THEN 10 WHEN 'croissant' THEN 8 ELSE 12 END, version = 0");
        MDC.clear();
    }

    @AfterEach
    void detach() {
        attachments.forEach(attachment -> {
            attachment.logger().detachAppender(attachment.appender());
            attachment.appender().stop();
        });
        attachments.clear();
        MDC.clear();
    }

    @Test
    void requestCompletionLogCarriesRequestIdInMdc() throws Exception {
        ListAppender<ILoggingEvent> appender = attach(RequestLoggingFilter.class);

        mockMvc.perform(get("/api/v1/menu").header(CorrelationIdFilter.HEADER, "log-req-001"))
                .andExpect(status().isOk());

        assertThat(appender.list).anySatisfy(event -> {
            assertThat(event.getFormattedMessage())
                    .contains("http_request", "path=/api/v1/menu", "status=200");
            assertThat(event.getMDCPropertyMap()).containsEntry("requestId", "log-req-001");
        });
    }

    @Test
    void orderCreatedLogCarriesIdempotencyContext() throws Exception {
        ListAppender<ILoggingEvent> appender = attach(CreateOrderService.class);

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "log-create-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated());

        assertThat(appender.list).anySatisfy(event -> {
            assertThat(event.getFormattedMessage()).contains("order_created", "lines=2");
            assertThat(event.getMDCPropertyMap())
                    .containsEntry("idemScope", "CREATE")
                    .containsEntry("idemKey", "log-create-001");
        });
    }

    /**
     * An unparsable path variable is converted by Spring's conversion service before the
     * controller runs, so it must be handled as a request-validation failure — not fall through to
     * the generic ErrorResponse branch (which would still answer 400 but would log the wrong
     * reason) and not become a 500 with a stack trace.
     */
    @Test
    void unparsablePathIdIsLoggedAsTypeMismatch() throws Exception {
        ListAppender<ILoggingEvent> appender = attach(ApiExceptionHandler.class);

        mockMvc.perform(get("/api/v1/orders/not-a-uuid"))
                .andExpect(status().isBadRequest());

        assertThat(appender.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("api_path_variable_mismatch", "variable=orderId", "requiredType=UUID"));
        assertThat(appender.list).allSatisfy(event -> assertThat(event.getLevel())
                .isNotEqualTo(Level.ERROR));
        assertThat(appender.list).noneSatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("api_framework_rejected"));
    }

    @Test
    void mdcContextRestoresPreviousValuesAndSanitizesInput() {
        MDC.put("orderId", "previous-order");

        try (MdcContext ignored = MdcContext.of()
                .put("orderId", "new-order")
                .put("idemScope", "PAY")
                .put("idemKey", "bad\nkey")) {
            assertThat(MDC.get("orderId")).isEqualTo("new-order");
            assertThat(MDC.get("idemScope")).isEqualTo("PAY");
            assertThat(MDC.get("idemKey")).isEqualTo("bad_key");
        }

        assertThat(MDC.get("orderId")).isEqualTo("previous-order");
        assertThat(MDC.get("idemScope")).isNull();
        assertThat(MDC.get("idemKey")).isNull();
    }

    private ListAppender<ILoggingEvent> attach(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        attachments.add(new AppenderAttachment(logger, appender));
        return appender;
    }

    private record AppenderAttachment(Logger logger, ListAppender<ILoggingEvent> appender) {}
}
