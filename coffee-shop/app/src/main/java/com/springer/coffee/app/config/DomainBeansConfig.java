package com.springer.coffee.app.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.common.idempotency.PayloadCanonicalizer;
import com.springer.coffee.owner.service.OwnerAuthenticator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wiring for shared-kernel and module services that need framework collaborators. */
@Configuration
public class DomainBeansConfig {

    @Bean
    public PayloadCanonicalizer payloadCanonicalizer(ObjectMapper objectMapper) {
        return new PayloadCanonicalizer(objectMapper);
    }

    @Bean
    public OwnerAuthenticator ownerAuthenticator(AppStartupProperties appStartupProperties) {
        return new OwnerAuthenticator(
                appStartupProperties.getOwnerUsername(), appStartupProperties.getOwnerPasswordVerifier());
    }
}
