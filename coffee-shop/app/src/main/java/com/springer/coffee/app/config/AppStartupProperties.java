package com.springer.coffee.app.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Fail-fast configuration properties.
 *
 * <p>Why this exists: a demo that fails to start for want of configuration cannot be reviewed,
 * and a first-request NullPointerException is the worst way to discover it. Bound properties are
 * validated by Spring at context startup, so a bad or missing value fails the boot with a precise
 * message instead.
 *
 * <p>Nothing sensitive is logged: only the presence and shape of values are reported.
 */
@Validated
@ConfigurationProperties(prefix = "coffee")
public class AppStartupProperties {

    /** Single configured shop currency, ISO-4217-like 3 letters. */
    @NotBlank(message = "coffee.currency must be set (e.g. USD)")
    @Pattern(regexp = "[A-Z]{3}", message = "coffee.currency must be 3 uppercase letters")
    private String currency;

    /** Owner account name used by the demo Basic scheme. */
    @NotBlank(message = "coffee.owner.username must be set")
    @Size(min = 3, max = 80, message = "coffee.owner.username must be 3..80 chars")
    private String ownerUsername;

    /**
     * PBKDF2-SHA256 verifier string, format: pbkdf2_sha256$iterations$saltB64$hashB64.
     * Never a plaintext password. Demo value is committed only for local use.
     */
    @NotBlank(message = "coffee.owner.password-verifier must be set")
    @Pattern(
            regexp = "^pbkdf2_sha256\\$\\d+\\$[A-Za-z0-9+/=]+\\$[A-Za-z0-9+/=]+$",
            message = "coffee.owner.password-verifier must be pbkdf2_sha256$iterations$saltB64$hashB64 (no plaintext)")
    private String ownerPasswordVerifier;

    /** Which datasource profile is active; used only for diagnostics, never for branching business logic. */
    private String profile = "default";

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getOwnerUsername() {
        return ownerUsername;
    }

    public void setOwnerUsername(String ownerUsername) {
        this.ownerUsername = ownerUsername;
    }

    public String getOwnerPasswordVerifier() {
        return ownerPasswordVerifier;
    }

    public void setOwnerPasswordVerifier(String ownerPasswordVerifier) {
        this.ownerPasswordVerifier = ownerPasswordVerifier;
    }

    public String getProfile() {
        return profile;
    }

    public void setProfile(String profile) {
        this.profile = profile;
    }
}
