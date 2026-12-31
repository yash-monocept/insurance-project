package com.insurance.insurancemgmt.integration.config;

import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires the partner integration core only when
 * {@code app.integration.enabled=true}. With the default {@code false}, no
 * integration configuration, validator, seeder, security chain, filter or
 * service bean is active; the application behaves as before and makes no
 * partner calls. JPA entities and Spring Data repositories are still mapped
 * but no partner or integration row is read or written.
 *
 * <p>M3/M4 components are wired by {@code PartnerSecurityConfig} and
 * {@code IntegrationPersistenceConfig} under the same flag. Outbound calls
 * and endpoints are added in M5/M7.</p>
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
@EnableConfigurationProperties(IntegrationProperties.class)
public class IntegrationConfig {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    Clock integrationClock() {
        return Clock.systemUTC();
    }

    @Bean
    EnvelopeValidator envelopeValidator() {
        return new EnvelopeValidator();
    }

    @Bean
    PartnerRegistry partnerRegistry(PartnerRepository partnerRepository, IntegrationProperties properties) {
        return new PartnerRegistry(partnerRepository, properties);
    }

    @Bean
    PartnerSeeder partnerSeeder(PartnerRepository partnerRepository, IntegrationProperties properties) {
        return new PartnerSeeder(partnerRepository, properties);
    }

    @Bean
    IntegrationStartupValidator integrationStartupValidator(IntegrationProperties properties) {
        return new IntegrationStartupValidator(properties);
    }
}
