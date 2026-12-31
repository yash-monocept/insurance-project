package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.config.PartnerRepository;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.user.UserRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.util.Optional;

/**
 * Wires M9 async lifecycle and recovery components (timeout sweeper, admin
 * retry / DLQ replay, status query) only when
 * {@code app.integration.enabled=true}.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationLifecycleConfig {

    @Bean
    CallbackTimeoutSweeper callbackTimeoutSweeper(
            IntegrationRequestRepository requestRepository,
            IntegrationRequestService requestService,
            PartnerRepository partnerRepository,
            IntegrationProperties properties,
            Clock clock,
            IntegrationMetrics integrationMetrics) {
        return new CallbackTimeoutSweeper(requestRepository, requestService, clock,
                partnerCode -> resolveCallbackTimeoutSeconds(partnerCode, partnerRepository, properties),
                integrationMetrics);
    }

    @Bean
    IntegrationRecoveryService integrationRecoveryService(
            IntegrationRequestRepository requestRepository,
            IntegrationRequestService requestService,
            SubmitClaimSurveyService submitClaimSurveyService,
            UserRepository userRepository,
            ObjectMapper objectMapper,
            Clock clock,
            IntegrationMetrics integrationMetrics) {
        return new IntegrationRecoveryService(requestRepository, requestService,
                submitClaimSurveyService, userRepository, objectMapper, clock,
                integrationMetrics);
    }

    private static long resolveCallbackTimeoutSeconds(String partnerCode,
                                                      PartnerRepository partnerRepository,
                                                      IntegrationProperties properties) {
        if (partnerCode != null) {
            Optional<Partner> partner = partnerRepository.findByCodeIgnoreCase(partnerCode);
            if (partner.isPresent() && partner.get().getCallbackTimeoutSeconds() != null
                    && partner.get().getCallbackTimeoutSeconds() > 0) {
                return partner.get().getCallbackTimeoutSeconds();
            }
            for (IntegrationProperties.PartnerDefinition definition : properties.partners()) {
                if (definition.code() != null
                        && definition.code().equalsIgnoreCase(partnerCode)
                        && definition.callbackTimeoutSeconds() > 0) {
                    return definition.callbackTimeoutSeconds();
                }
            }
        }
        return CallbackTimeoutSweeper.DEFAULT_CALLBACK_TIMEOUT_SECONDS;
    }
}
