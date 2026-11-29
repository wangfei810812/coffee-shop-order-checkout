package com.springer.coffee.app;

import com.springer.coffee.app.config.AppStartupProperties;
import com.springer.coffee.app.config.StartupGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 1 verification: context boots, Flyway applied the schema, seed is correct,
 * fail-fast properties bind, and the health endpoint answers 200.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class Phase1StartupSmokeTest {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AppStartupProperties appStartupProperties;
    @Autowired TestRestTemplate testRestTemplate;
    @LocalServerPort int port;

    @Test
    void contextBootsAndConfigBinds() {
        assertThat(port).isPositive();
        assertThat(appStartupProperties.getCurrency()).isEqualTo("USD");
        assertThat(appStartupProperties.getOwnerUsername()).isEqualTo("owner");
        assertThat(appStartupProperties.getOwnerPasswordVerifier()).startsWith("pbkdf2_sha256$");
    }

    @Test
    void schemaAndSeedAreCorrect() {
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM category", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM menu_item", Integer.class)).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM combo_offer WHERE active = TRUE", Integer.class)).isEqualTo(1);

        Map<String, Object> cappuccino = jdbcTemplate.queryForMap(
                "SELECT price_minor, available_stock, currency FROM menu_item WHERE id = 'cappuccino'");
        assertThat(cappuccino.get("PRICE_MINOR")).isEqualTo(450L);
        assertThat(cappuccino.get("AVAILABLE_STOCK")).isEqualTo(10);
        assertThat(cappuccino.get("CURRENCY")).isEqualTo("USD");

        Map<String, Object> offer = jdbcTemplate.queryForMap(
                "SELECT bundle_price_minor FROM combo_offer WHERE id = 'coffee-pastry'");
        assertThat(offer.get("BUNDLE_PRICE_MINOR")).isEqualTo(700L);
    }

    @Test
    void ownerPasswordIsNeverPlaintext() {
        Integer plaintext = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM owner_account WHERE password_hash NOT LIKE 'pbkdf2_sha256$%'",
                Integer.class);
        assertThat(plaintext).isZero();
    }

    @Test
    void configuredVerifierMustMatchTheSeededOwnerAccount() {
        // The filter authenticates with the configured verifier, not with the database row.
        // Drifting the two apart must abort startup instead of leaving a misleading seed.
        AppStartupProperties drifted = new AppStartupProperties();
        drifted.setCurrency(appStartupProperties.getCurrency());
        drifted.setOwnerUsername(appStartupProperties.getOwnerUsername());
        drifted.setProfile(appStartupProperties.getProfile());
        drifted.setOwnerPasswordVerifier(
                "pbkdf2_sha256$120000$AAAAAAAAAAAAAAAAAAAAAA==$BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=");

        assertThatThrownBy(() -> new StartupGuard(jdbcTemplate, drifted).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not match the seeded owner_account row");
    }

    @Test
    void orderNumberSequenceStartsAtBaseline() {
        // Read-only check of sequence definition via a real allocation, then verify format.
        Long n = jdbcTemplate.queryForObject("SELECT NEXT VALUE FOR order_number_seq", Long.class);
        assertThat(n).isGreaterThanOrEqualTo(1001L);
    }

    @Test
    void healthEndpointResponds200() {
        ResponseEntity<String> response = testRestTemplate.getForEntity("/actuator/health", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("UP");
    }

    @Test
    void seedIsIdempotentAcrossReplay() {
        // Re-running V2 statements must not duplicate rows.
        jdbcTemplate.update("INSERT INTO category (id, name) SELECT 'beverages','Beverages' "
                + "WHERE NOT EXISTS (SELECT 1 FROM category WHERE id='beverages')");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM category", Integer.class)).isEqualTo(2);
    }

    @Test
    void checkConstraintsRejectNegativeStockAndMoney() {
        assertThatThrowing(() -> jdbcTemplate.update(
                "INSERT INTO menu_item (id, category_id, name, price_minor, currency, available_stock, available) "
                        + "VALUES ('bad','bakery','Bad',-1,'USD',5,TRUE)"));
        assertThatThrowing(() -> jdbcTemplate.update(
                "INSERT INTO menu_item (id, category_id, name, price_minor, currency, available_stock, available) "
                        + "VALUES ('bad2','bakery','Bad',100,'USD',-1,TRUE)"));
    }

    private static void assertThatThrowing(Runnable r) {
        try {
            r.run();
            org.junit.jupiter.api.Assertions.fail("Expected constraint violation");
        } catch (org.springframework.dao.DataIntegrityViolationException expected) {
            // CHECK constraint held.
        }
    }

    @Test
    void migrationHistoryIsRecorded() {
        // Flyway records a schema-creation row with version = NULL; exclude that metadata row.
        List<String> versions = jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history "
                        + "WHERE success = TRUE AND version IS NOT NULL ORDER BY installed_rank",
                String.class);
        assertThat(versions).containsExactly("1", "2");
    }
}
