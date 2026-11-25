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
    public PayloadCanonicalizer payloadCanonicalizer(ObjectMapper mapper) {
        return new PayloadCanonicalizer(mapper);
    }

    @Bean
    public OwnerAuthenticator ownerAuthenticator(AppStartupProperties properties) {
        return new OwnerAuthenticator(
                properties.getOwnerUsername(), properties.getOwnerPasswordVerifier());
    }
}
