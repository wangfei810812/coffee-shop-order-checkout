package com.springer.coffee.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Bootstrap for the modular monolith.
 *
 * <p>Module boundaries (ADR-005):
 * <pre>
 *   app     -> catalog, orders, payment, owner, common   (HTTP adapters + wiring)
 *   orders  -> catalog, common                           (pricing reads catalogue)
 *   payment -> catalog, orders, common                   (approval touches inventory + order)
 *   owner   -> common                                    (auth + paid-queue read)
 *   common  -> (none)                                    (shared kernel)
 * </pre>
 * There are no cycles: higher layers depend downward only.
 */
@SpringBootApplication(scanBasePackages = "com.springer.coffee")
@ConfigurationPropertiesScan("com.springer.coffee")
public class CoffeeShopApplication {

    public static void main(String[] args) {
        SpringApplication.run(CoffeeShopApplication.class, args);
    }
}
