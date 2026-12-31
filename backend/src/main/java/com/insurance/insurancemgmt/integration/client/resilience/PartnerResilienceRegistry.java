package com.insurance.insurancemgmt.integration.client.resilience;

import com.insurance.insurancemgmt.integration.config.IntegrationProperties;

import java.time.Clock;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Holds one {@link PartnerResilience} state per partner code so the circuit
 * breaker and bulkhead are shared across all requests for that partner.
 */
public class PartnerResilienceRegistry {

    private final ConcurrentMap<String, PartnerResilience> states = new ConcurrentHashMap<>();
    private final IntegrationProperties.Resilience config;
    private final Clock clock;

    public PartnerResilienceRegistry(IntegrationProperties.Resilience config, Clock clock) {
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public PartnerResilience forPartner(String partnerCode) {
        if (partnerCode == null || partnerCode.isBlank()) {
            throw new IllegalArgumentException("partnerCode must not be blank");
        }
        String key = partnerCode.trim().toUpperCase(Locale.ROOT);
        return states.computeIfAbsent(key, code -> new PartnerResilience(
                code,
                config.circuitFailureThreshold(),
                config.circuitOpenDurationSeconds() * 1000L,
                config.halfOpenMaxCalls(),
                config.bulkheadMaxConcurrent(),
                clock));
    }

    /** Clears all per-partner state (used by tests and operational resets). */
    public void clear() {
        states.clear();
    }
}
