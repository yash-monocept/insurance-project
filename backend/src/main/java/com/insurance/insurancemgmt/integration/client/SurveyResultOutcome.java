package com.insurance.insurancemgmt.integration.client;

/**
 * Internal callback outcome after the ACL maps the partner result payload
 * (M5/M7). Keeps the partner wire shape out of the callback state machine.
 */
public record SurveyResultOutcome(String claimNumber, String partnerReference,
                                  Status status, String failureReason) {

    public enum Status {
        COMPLETED,
        FAILED
    }

    public SurveyResultOutcome {
        if (claimNumber == null || claimNumber.isBlank()) {
            throw new IllegalArgumentException("claimNumber must not be blank");
        }
        if (partnerReference == null || partnerReference.isBlank()) {
            throw new IllegalArgumentException("partnerReference must not be blank");
        }
        if (status == null) {
            throw new IllegalArgumentException("status is required");
        }
    }
}
