package com.insurance.insurancemgmt.integration.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires integration metrics only when {@code app.integration.enabled=true};
 * with the flag off no integration meter is registered.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationObservabilityConfig {

    @Bean
    IntegrationMetrics integrationMetrics(MeterRegistry meterRegistry) {
        return new IntegrationMetrics(meterRegistry);
    }
}
