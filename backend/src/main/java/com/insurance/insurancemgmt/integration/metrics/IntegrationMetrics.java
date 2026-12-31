package com.insurance.insurancemgmt.integration.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Objects;

/**
 * Micrometer instrumentation for the partner integration (M11).
 *
 * <p>Metric names and tags are stable for dashboards/alerts:</p>
 * <ul>
 *   <li>{@code integration.submit.requests{partner,outcome}}
 *       (+ {@code integration.submit.duration})</li>
 *   <li>{@code integration.callback.requests{partner,outcome}}
 *       (+ {@code integration.callback.duration})</li>
 *   <li>{@code integration.timeouts{partner}}</li>
 *   <li>{@code integration.recovery.requests{partner,outcome}}</li>
 *   <li>{@code integration.errors{operation,partner,error_code}}</li>
 * </ul>
 *
 * <p>A null registry is accepted for unit tests and acts as a no-op.</p>
 */
public class IntegrationMetrics {

    public static final String SUBMIT_REQUESTS = "integration.submit.requests";
    public static final String SUBMIT_DURATION = "integration.submit.duration";
    public static final String CALLBACK_REQUESTS = "integration.callback.requests";
    public static final String CALLBACK_DURATION = "integration.callback.duration";
    public static final String TIMEOUTS = "integration.timeouts";
    public static final String RECOVERY_REQUESTS = "integration.recovery.requests";
    public static final String ERRORS = "integration.errors";

    private final MeterRegistry registry;

    public IntegrationMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordSubmit(String partner, String outcome, Duration duration) {
        if (registry == null) {
            return;
        }
        String safePartner = safe(partner);
        Counter.builder(SUBMIT_REQUESTS)
                .tag("partner", safePartner)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
        Timer.builder(SUBMIT_DURATION)
                .tag("partner", safePartner)
                .tag("outcome", outcome)
                .register(registry)
                .record(Objects.requireNonNullElse(duration, Duration.ZERO));
    }

    public void recordCallback(String partner, String outcome, Duration duration) {
        if (registry == null) {
            return;
        }
        String safePartner = safe(partner);
        Counter.builder(CALLBACK_REQUESTS)
                .tag("partner", safePartner)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
        Timer.builder(CALLBACK_DURATION)
                .tag("partner", safePartner)
                .tag("outcome", outcome)
                .register(registry)
                .record(Objects.requireNonNullElse(duration, Duration.ZERO));
    }

    public void recordTimeout(String partner) {
        if (registry == null) {
            return;
        }
        Counter.builder(TIMEOUTS)
                .tag("partner", safe(partner))
                .register(registry)
                .increment();
    }

    public void recordRecovery(String partner, String outcome) {
        if (registry == null) {
            return;
        }
        Counter.builder(RECOVERY_REQUESTS)
                .tag("partner", safe(partner))
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordError(String operation, String partner, String errorCode) {
        if (registry == null) {
            return;
        }
        Counter.builder(ERRORS)
                .tag("operation", operation)
                .tag("partner", safe(partner))
                .tag("error_code", safe(errorCode))
                .register(registry)
                .increment();
    }

    private String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
