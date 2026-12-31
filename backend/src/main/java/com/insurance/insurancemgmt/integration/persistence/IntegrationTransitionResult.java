package com.insurance.insurancemgmt.integration.persistence;

/**
 * Outcome of a compare-and-set transition. When {@code applied} is false the
 * caller must re-read {@code request} and decide based on its current state
 * (ADR-0006).
 */
public record IntegrationTransitionResult(boolean applied, IntegrationRequest request) {

    public IntegrationTransitionResult {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
    }
}
