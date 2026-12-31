package com.insurance.insurancemgmt.integration.client.resilience;

import com.insurance.insurancemgmt.integration.support.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class PartnerResilienceTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-30T10:00:00Z"));

    @Test
    void circuitOpensAfterConsecutiveFailuresAndRecoversAfterOpenDuration() {
        PartnerResilience resilience = new PartnerResilience(
                "XBANK", 2, 30_000, 1, 4, clock);

        assertThat(resilience.tryAcquireCircuit()).isTrue();
        resilience.recordFailure();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.CLOSED);
        assertThat(resilience.tryAcquireCircuit()).isTrue();
        resilience.recordFailure();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.OPEN);

        assertThat(resilience.tryAcquireCircuit()).isFalse();

        clock.advance(Duration.ofSeconds(29));
        assertThat(resilience.tryAcquireCircuit()).isFalse();

        clock.advance(Duration.ofSeconds(1));
        assertThat(resilience.tryAcquireCircuit()).isTrue();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.HALF_OPEN);
        // Only one half-open trial call is allowed.
        assertThat(resilience.tryAcquireCircuit()).isFalse();

        resilience.recordSuccess();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.CLOSED);
        assertThat(resilience.consecutiveFailures()).isZero();
    }

    @Test
    void halfOpenFailureReopensTheCircuitForAnotherFullOpenWindow() {
        PartnerResilience resilience = new PartnerResilience(
                "XBANK", 1, 30_000, 1, 2, clock);

        assertThat(resilience.tryAcquireCircuit()).isTrue();
        resilience.recordFailure();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.OPEN);

        clock.advance(Duration.ofSeconds(30));
        assertThat(resilience.tryAcquireCircuit()).isTrue();
        resilience.recordFailure();
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.OPEN);

        clock.advance(Duration.ofSeconds(15));
        assertThat(resilience.tryAcquireCircuit()).isFalse();
        clock.advance(Duration.ofSeconds(15));
        assertThat(resilience.tryAcquireCircuit()).isTrue();
    }

    @Test
    void bulkheadLimitsConcurrentCallsAndReleasesPermits() {
        PartnerResilience resilience = new PartnerResilience(
                "XBANK", 5, 30_000, 1, 2, clock);

        assertThat(resilience.tryAcquireBulkhead()).isTrue();
        assertThat(resilience.tryAcquireBulkhead()).isTrue();
        assertThat(resilience.tryAcquireBulkhead()).isFalse();
        assertThat(resilience.availableBulkheadPermits()).isZero();

        resilience.releaseBulkhead();
        assertThat(resilience.availableBulkheadPermits()).isEqualTo(1);
        assertThat(resilience.tryAcquireBulkhead()).isTrue();
    }

    @Test
    void registrySharesStatePerPartnerCodeCaseInsensitively() {
        PartnerResilienceRegistry registry = new PartnerResilienceRegistry(
                new com.insurance.insurancemgmt.integration.config.IntegrationProperties.Resilience(
                        2, 10, 2.0, 100, 3, 30, 1, 5, 30, 0),
                clock);

        PartnerResilience first = registry.forPartner("xbank");
        PartnerResilience second = registry.forPartner("XBANK");
        assertThat(first).isSameAs(second);
        assertThat(first.partnerCode()).isEqualTo("XBANK");

        first.recordFailure();
        first.recordFailure();
        first.recordFailure();
        assertThat(first.state()).isEqualTo(PartnerResilience.CircuitState.OPEN);
        assertThat(registry.forPartner("XBANK").tryAcquireCircuit()).isFalse();

        registry.clear();
        assertThat(registry.forPartner("XBANK").state())
                .isEqualTo(PartnerResilience.CircuitState.CLOSED);
    }
}
