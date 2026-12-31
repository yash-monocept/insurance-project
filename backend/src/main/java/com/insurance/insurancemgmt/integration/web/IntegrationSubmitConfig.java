package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.PartnerClient;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.PartnerRegistry;
import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires the M5 submit orchestration only when the integration feature flag is
 * enabled.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationSubmitConfig {

    @Bean
    SubmitClaimSurveyService submitClaimSurveyService(
            EnvelopeValidator envelopeValidator,
            PartnerRegistry partnerRegistry,
            PartnerClient partnerClient,
            IntegrationRequestService requestService,
            IdempotencyService idempotencyService,
            ObjectMapper objectMapper,
            Clock clock,
            IntegrationProperties properties,
            IntegrationMetrics integrationMetrics) {
        return new SubmitClaimSurveyService(envelopeValidator, partnerRegistry, partnerClient,
                requestService, idempotencyService, objectMapper, clock, properties,
                integrationMetrics);
    }
}
