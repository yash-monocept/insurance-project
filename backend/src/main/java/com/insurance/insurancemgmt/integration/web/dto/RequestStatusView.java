package com.insurance.insurancemgmt.integration.web.dto;

import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Status and timeline view for an integration request (M9).
 */
public record RequestStatusView(
        UUID correlationId,
        String partnerCode,
        String messageType,
        IntegrationStatus status,
        String partnerReference,
        String failureCode,
        String failureMessage,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt,
        List<TimelineEntry> timeline) {

    /**
     * One entry in the status transition timeline.
     */
    public record TimelineEntry(
            Instant changedAt,
            IntegrationStatus previousStatus,
            IntegrationStatus newStatus,
            String reason) {
    }
}
