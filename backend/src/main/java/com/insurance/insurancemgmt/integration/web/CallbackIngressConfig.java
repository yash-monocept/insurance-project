package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.xbank.XBankMapper;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires the M7/M9 callback ingress components only when the integration
 * feature flag is enabled.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class CallbackIngressConfig {

    @Bean
    CallbackTransactionService callbackTransactionService(
            XBankMapper xbankMapper,
            IntegrationRequestService requestService,
            IdempotencyService idempotencyService,
            IntegrationMessageService messageService,
            ObjectMapper objectMapper,
            Clock clock,
            IntegrationProperties properties) {
        return new CallbackTransactionService(xbankMapper, requestService,
                idempotencyService, messageService, objectMapper, clock,
                properties.resilience().idempotencyExpirationDays());
    }

    @Bean
    CallbackRejectionRecorder callbackRejectionRecorder(
            IntegrationMessageService messageService,
            ObjectMapper objectMapper) {
        return new CallbackRejectionRecorder(messageService, objectMapper);
    }

    @Bean
    CallbackIngressService callbackIngressService(
            EnvelopeValidator envelopeValidator,
            CallbackTransactionService transactionService,
            IdempotencyService idempotencyService,
            IntegrationMessageService messageService,
            ObjectMapper objectMapper,
            CallbackRejectionRecorder rejectionRecorder,
            IntegrationMetrics integrationMetrics) {
        return new CallbackIngressService(envelopeValidator, transactionService,
                idempotencyService, messageService, objectMapper, rejectionRecorder,
                integrationMetrics);
    }
}
