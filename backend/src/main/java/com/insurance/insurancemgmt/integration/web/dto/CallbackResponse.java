package com.insurance.insurancemgmt.integration.web.dto;

/**
 * Body returned inside the standard {@code ApiResponse} wrapper for
 * {@code POST /internal/integration/callbacks} (M7).
 */
public record CallbackResponse(
        String correlationId,
        String status,
        String partnerReference) {
}
