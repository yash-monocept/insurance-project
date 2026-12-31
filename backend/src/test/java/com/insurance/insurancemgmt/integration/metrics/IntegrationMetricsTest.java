package com.insurance.insurancemgmt.integration.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class IntegrationMetricsTest {

    private SimpleMeterRegistry registry;
    private IntegrationMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new IntegrationMetrics(registry);
    }

    @Test
    void recordsSubmitCountersAndDurationTaggedByPartnerAndOutcome() {
        metrics.recordSubmit("XBANK", "success", Duration.ofMillis(120));
        metrics.recordSubmit("XBANK", "success", Duration.ofMillis(80));
        metrics.recordSubmit("XBANK", "error", Duration.ofMillis(500));

        Counter success = registry.get(IntegrationMetrics.SUBMIT_REQUESTS)
                .tags("partner", "XBANK", "outcome", "success").counter();
        Counter error = registry.get(IntegrationMetrics.SUBMIT_REQUESTS)
                .tags("partner", "XBANK", "outcome", "error").counter();
        Timer timer = registry.get(IntegrationMetrics.SUBMIT_DURATION)
                .tags("partner", "XBANK", "outcome", "success").timer();

        assertThat(success.count()).isEqualTo(2.0);
        assertThat(error.count()).isEqualTo(1.0);
        assertThat(timer.count()).isEqualTo(2);
        assertThat(timer.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
                .isEqualTo(200.0);
    }

    @Test
    void recordsCallbackTimeoutsRecoveryAndErrors() {
        metrics.recordCallback("XBANK", "success", Duration.ofMillis(25));
        metrics.recordTimeout("XBANK");
        metrics.recordTimeout("XBANK");
        metrics.recordRecovery("XBANK", "success");
        metrics.recordError("submit", "XBANK", "PARTNER_UNAVAILABLE");

        assertThat(registry.get(IntegrationMetrics.CALLBACK_REQUESTS)
                .tags("partner", "XBANK", "outcome", "success").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(IntegrationMetrics.CALLBACK_DURATION)
                .tags("partner", "XBANK", "outcome", "success").timer().count()).isEqualTo(1);
        assertThat(registry.get(IntegrationMetrics.TIMEOUTS)
                .tag("partner", "XBANK").counter().count()).isEqualTo(2.0);
        assertThat(registry.get(IntegrationMetrics.RECOVERY_REQUESTS)
                .tags("partner", "XBANK", "outcome", "success").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(IntegrationMetrics.ERRORS)
                .tags("operation", "submit", "partner", "XBANK",
                        "error_code", "PARTNER_UNAVAILABLE").counter().count()).isEqualTo(1.0);
    }

    @Test
    void missingValuesUseStableUnknownTags() {
        metrics.recordSubmit(null, "success", null);
        metrics.recordTimeout(" ");

        assertThat(registry.get(IntegrationMetrics.SUBMIT_REQUESTS)
                .tags("partner", "unknown", "outcome", "success").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(IntegrationMetrics.TIMEOUTS)
                .tag("partner", "unknown").counter().count()).isEqualTo(1.0);
    }

    @Test
    void nullRegistryActsAsNoOpForUnitTests() {
        IntegrationMetrics noop = new IntegrationMetrics(null);
        assertThatCode(() -> {
            noop.recordSubmit("XBANK", "success", Duration.ofMillis(1));
            noop.recordCallback("XBANK", "error", Duration.ofMillis(1));
            noop.recordTimeout("XBANK");
            noop.recordRecovery("XBANK", "error");
            noop.recordError("submit", "XBANK", "INTERNAL_ERROR");
        }).doesNotThrowAnyException();
    }
}
