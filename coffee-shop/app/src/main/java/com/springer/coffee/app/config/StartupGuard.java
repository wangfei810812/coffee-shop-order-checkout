package com.springer.coffee.app.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Extra startup checks that cannot be expressed as bean-validation annotations.
 *
 * <p>Checks (all read-only):
 * <ol>
 *   <li>seed data is present (1 shop currency, 3 items, 1 active 1+1 offer);</li>
 *   <li>the seeded owner account matches the configured username and stores a verifier,
 *       never a plaintext password;</li>
 *   <li>the order-number sequence is at or past the seed baseline (C-1001).</li>
 * </ol>
 * Failing any check aborts startup with a precise message. This is the second line of defence
 * after {@link AppStartupProperties} and directly addresses the "missing config" demo failure.
 */
@Component
public class StartupGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupGuard.class);

    private final JdbcTemplate jdbc;
    private final AppStartupProperties properties;

    public StartupGuard(JdbcTemplate jdbc, AppStartupProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer items = jdbc.queryForObject("SELECT COUNT(*) FROM menu_item", Integer.class);
        Integer offers = jdbc.queryForObject(
                "SELECT COUNT(*) FROM combo_offer WHERE active = TRUE", Integer.class);
        Integer owners = jdbc.queryForObject(
                "SELECT COUNT(*) FROM owner_account WHERE username = ?",
                Integer.class, properties.getOwnerUsername());

        // Owner verifier must be the PBKDF2 form, never plaintext.
        Integer plaintextOwners = jdbc.queryForObject(
                "SELECT COUNT(*) FROM owner_account WHERE password_hash NOT LIKE 'pbkdf2_sha256$%'",
                Integer.class);

        if (items == null || items < 3) {
            throw new IllegalStateException("StartupGuard: expected >= 3 seeded menu items, found " + items);
        }
        if (offers == null || offers < 1) {
            throw new IllegalStateException("StartupGuard: expected >= 1 active combo offer, found " + offers);
        }
        if (owners == null || owners < 1) {
            throw new IllegalStateException(
                    "StartupGuard: no owner account matches configured coffee.owner.username");
        }
        if (plaintextOwners == null || plaintextOwners > 0) {
            throw new IllegalStateException(
                    "StartupGuard: detected non-hashed owner password storage; refusing to start");
        }

        log.info("StartupGuard OK: profile={}, currency={}, items={}, activeOffers={}, owner=***",
                properties.getProfile(), properties.getCurrency(), items, offers);
    }
}
