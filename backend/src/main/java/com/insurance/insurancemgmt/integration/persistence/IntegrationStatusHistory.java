package com.insurance.insurancemgmt.integration.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Objects;

/**
 * Append-only status timeline for an integration request, mirroring
 * {@code claim_status_history} (ADR-0006).
 */
@Entity
@Table(name = "integration_status_history",
        indexes = @Index(name = "idx_integration_status_history_request",
                columnList = "integration_request_id"))
public class IntegrationStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "integration_request_id", nullable = false, updatable = false)
    private IntegrationRequest request;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", length = 30, updatable = false)
    private IntegrationStatus previousStatus;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "new_status", nullable = false, length = 30, updatable = false)
    private IntegrationStatus newStatus;

    @Size(max = 1000)
    @Column(name = "reason", length = 1000, updatable = false)
    private String reason;

    @NotNull
    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    protected IntegrationStatusHistory() {
    }

    IntegrationStatusHistory(IntegrationRequest request, IntegrationStatus previousStatus,
                             IntegrationStatus newStatus, String reason, Instant changedAt) {
        this.request = Objects.requireNonNull(request, "request");
        this.previousStatus = previousStatus;
        this.newStatus = Objects.requireNonNull(newStatus, "newStatus");
        this.reason = reason;
        this.changedAt = Objects.requireNonNull(changedAt, "changedAt");
    }

    public Long getId() {
        return id;
    }

    public IntegrationRequest getRequest() {
        return request;
    }

    public IntegrationStatus getPreviousStatus() {
        return previousStatus;
    }

    public IntegrationStatus getNewStatus() {
        return newStatus;
    }

    public String getReason() {
        return reason;
    }

    public Instant getChangedAt() {
        return changedAt;
    }
}
