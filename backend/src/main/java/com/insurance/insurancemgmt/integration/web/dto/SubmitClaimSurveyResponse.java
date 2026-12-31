package com.insurance.insurancemgmt.integration.web.dto;

/**
 * Body returned inside the standard {@code ApiResponse} wrapper for
 * {@code POST /api/integration/claim-surveys} (M5, ADR-0004).
 */
public record SubmitClaimSurveyResponse(
        String correlationId,
        String status,
        String partnerReference) {
}
