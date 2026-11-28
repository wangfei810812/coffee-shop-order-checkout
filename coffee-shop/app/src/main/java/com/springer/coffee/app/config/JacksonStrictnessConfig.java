package com.springer.coffee.app.config;

import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Rejects scalar coercion into integers instead of silently rewriting the request.
 *
 * <p>Jackson accepts {@code 2.5}, {@code 1.0}, {@code "2"} and {@code true} as an
 * {@code Integer} target by default, truncating or parsing them. Bean Validation cannot see
 * that loss — {@code @Min}/{@code @Max} only inspect the already-coerced value — so the
 * request must fail here, while binding, before validation or the idempotency hash run.
 * The contract declares {@code type: integer}; this is where that declaration is enforced.
 */
@Configuration(proxyBeanMethods = false)
public class JacksonStrictnessConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer strictIntegerBinding() {
        return builder -> builder.postConfigurer(objectMapper -> objectMapper
                .coercionConfigFor(LogicalType.Integer)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.String, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
    }
}
