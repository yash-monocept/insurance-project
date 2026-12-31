package com.insurance.insurancemgmt.integration.client.resilience;

import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/**
 * Per-partner circuit breaker and bulkhead for outbound partner calls (M5).
 *
 * <p>The circuit breaker opens after a configured number of consecutive
 * transport/5xx failures, rejects calls while open and allows a limited number
 * of half-open trial calls after the open duration. The bulkhead caps the
 * number of concurrent outbound calls so one failing partner cannot exhaust
 * request threads (ADR-0004).</p>
 */
public final class PartnerResilience {

    public enum CircuitState {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private final String partnerCode;
    private final int failureThreshold;
    private final long openDurationMillis;
    private final int halfOpenMaxCalls;
    private final Semaphore bulkhead;
    private final Clock clock;

    private CircuitState state = CircuitState.CLOSED;
    private int consecutiveFailures;
    private long openedAtMillis;
    private int halfOpenInFlight;

    public PartnerResilience(String partnerCode, int failureThreshold,
                             long openDurationMillis, int halfOpenMaxCalls,
                             int bulkheadMaxConcurrent, Clock clock) {
        this.partnerCode = Objects.requireNonNull(partnerCode, "partnerCode");
        this.failureThreshold = Math.max(1, failureThreshold);
        this.openDurationMillis = Math.max(1L, openDurationMillis);
        this.halfOpenMaxCalls = Math.max(1, halfOpenMaxCalls);
        this.bulkhead = new Semaphore(Math.max(1, bulkheadMaxConcurrent), true);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public String partnerCode() {
        return partnerCode;
    }

    /** Attempts to enter the per-partner bulkhead. Callers must release on success. */
    public boolean tryAcquireBulkhead() {
        return bulkhead.tryAcquire();
    }

    public void releaseBulkhead() {
        bulkhead.release();
    }

    /**
     * Circuit gate checked before every outbound attempt. Returns {@code false}
     * when the circuit is open, or when the half-open trial slots are taken.
     */
    public synchronized boolean tryAcquireCircuit() {
        long now = clock.millis();
        if (state == CircuitState.OPEN) {
            if (now - openedAtMillis >= openDurationMillis) {
                state = CircuitState.HALF_OPEN;
                halfOpenInFlight = 1;
                return true;
            }
            return false;
        }
        if (state == CircuitState.HALF_OPEN) {
            if (halfOpenInFlight < halfOpenMaxCalls) {
                halfOpenInFlight++;
                return true;
            }
            return false;
        }
        return true;
    }

    /** Records a successful (or partner-reachable 4xx) response. */
    public synchronized void recordSuccess() {
        state = CircuitState.CLOSED;
        consecutiveFailures = 0;
        halfOpenInFlight = 0;
    }

    /** Records a transport timeout/connection error or partner 5xx. */
    public synchronized void recordFailure() {
        long now = clock.millis();
        if (state == CircuitState.HALF_OPEN) {
            state = CircuitState.OPEN;
            openedAtMillis = now;
            halfOpenInFlight = 0;
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            state = CircuitState.OPEN;
            openedAtMillis = now;
        }
    }

    public synchronized CircuitState state() {
        return state;
    }

    public synchronized int consecutiveFailures() {
        return consecutiveFailures;
    }

    public int availableBulkheadPermits() {
        return bulkhead.availablePermits();
    }
}
