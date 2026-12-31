package com.insurance.insurancemgmt.integration.persistence;

import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.time.Clock;

/**
 * Wires the M4 persistence services and the correlation MDC filter behind
 * {@code app.integration.enabled=true}. With the flag off these beans are
 * absent; the JPA entities/repositories are still mapped but unused.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationPersistenceConfig {

    @Bean
    IntegrationRequestService integrationRequestService(
            IntegrationRequestRepository requestRepository,
            IntegrationStatusHistoryRepository historyRepository,
            Clock clock) {
        return new IntegrationRequestService(requestRepository, historyRepository, clock);
    }

    @Bean
    IntegrationMessageService integrationMessageService(
            IntegrationMessageRepository messageRepository, Clock clock) {
        return new IntegrationMessageService(messageRepository, clock);
    }

    @Bean
    IdempotencyService idempotencyService(IdempotencyKeyRepository repository, Clock clock) {
        return new IdempotencyService(repository, clock);
    }

    @Bean
    FilterRegistrationBean<CorrelationIdFilter> integrationCorrelationIdFilterRegistration() {
        FilterRegistrationBean<CorrelationIdFilter> registration =
                new FilterRegistrationBean<>(new CorrelationIdFilter());
        registration.setName("integrationCorrelationIdFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
