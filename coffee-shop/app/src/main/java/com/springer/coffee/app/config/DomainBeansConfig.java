package com.springer.coffee.app.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springer.coffee.common.idempotency.PayloadCanonicalizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wiring for shared-kernel domain services that need a framework collaborator. */
@Configuration
public class DomainBeansConfig {

    @Bean
    public PayloadCanonicalizer payloadCanonicalizer(ObjectMapper mapper) {
        return new PayloadCanonicalizer(mapper);
    }
}
