package com.insurance.insurancemgmt.integration.envelope;

/**
 * One field-level validation problem in a partner integration error response.
 */
public record IntegrationErrorDetail(String field, String issue) {
}
