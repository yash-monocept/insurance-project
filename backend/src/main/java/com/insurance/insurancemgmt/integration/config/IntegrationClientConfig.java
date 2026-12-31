package com.insurance.insurancemgmt.integration.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.PartnerClient;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.client.xbank.XBankMapper;
import com.insurance.insurancemgmt.integration.client.xbank.XBankPartnerClient;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Wires the outbound partner client and per-partner resilience state (M5)
 * only when {@code app.integration.enabled=true}. With the flag off no client
 * bean or HTTP call machinery exists.
 */
@Configuration
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationClientConfig {

    @Bean
    PartnerResilienceRegistry partnerResilienceRegistry(IntegrationProperties properties,
                                                        Clock clock) {
        return new PartnerResilienceRegistry(properties.resilience(), clock);
    }

    @Bean
    XBankMapper xBankMapper() {
        return new XBankMapper();
    }

    @Bean
    PartnerClient partnerClient(ObjectMapper objectMapper,
                                PartnerHmacSigner partnerHmacSigner,
                                PartnerResilienceRegistry resilienceRegistry,
                                IntegrationProperties properties,
                                Clock clock) {
        return new XBankPartnerClient(objectMapper, partnerHmacSigner, resilienceRegistry,
                properties.resilience(), clock);
    }
}
