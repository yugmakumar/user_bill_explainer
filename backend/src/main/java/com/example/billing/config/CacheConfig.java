package com.example.billing.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Turns on Spring's cache annotations. Spring Boot builds the Caffeine cache manager
 * from the spring.cache settings in application.yml. Kept off BillingApplication so
 * test slices, which always load the main class, don't pick it up.
 */
@Configuration
@EnableCaching
public class CacheConfig {
}
