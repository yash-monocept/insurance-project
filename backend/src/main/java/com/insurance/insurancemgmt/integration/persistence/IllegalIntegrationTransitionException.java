package com.insurance.insurancemgmt.integration.persistence;

/**
 * Raised when a caller attempts a transition the integration state machine
 * does not allow (ADR-0006).
 */
public class IllegalIntegrationTransitionException extends RuntimeException {

    private final IntegrationStatus from;
    private final IntegrationStatus to;

    public IllegalIntegrationTransitionException(IntegrationStatus from, IntegrationStatus to) {
        super("Illegal integration status transition from " + from + " to " + to);
        this.from = from;
        this.to = to;
    }

    public IntegrationStatus getFrom() {
        return from;
    }

    public IntegrationStatus getTo() {
        return to;
    }
}
