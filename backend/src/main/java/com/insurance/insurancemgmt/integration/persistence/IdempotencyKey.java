package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;

/**
 * Idempotency record for one business effect (ADR-0006).
 *
 * <p>The unique {@code (partner_code, idempotency_key)} constraint is the
 * source of truth. A duplicate with the same request hash replays the stored
 * response snapshot; a different hash is {@code DUPLICATE_REQUEST}.</p>
 */
@Entity
@Table(name = "idempotency_key",
        uniqueConstraints = @UniqueConstraint(name = "uk_idempotency_key_partner_key",
                columnNames = {"partner_code", "idempotency_key"}))
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @Size(max = 40)
    @Column(name = "partner_code", nullable = false, length = 40, updatable = false)
    private String partnerCode;

    @NotNull
    @Size(min = 8, max = 128)
    @Column(name = "idempotency_key", nullable = false, length = 128, updatable = false)
    private String idempotencyKey;

    @NotNull
    @Size(min = 1, max = 64)
    @Column(name = "request_hash", nullable = false, length = 64, updatable = false)
    private String requestHash;

    @Column(name = "request_id", updatable = false)
    private Long requestId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_snapshot")
    private JsonNode responseSnapshot;

    @Column(name = "response_status")
    private Integer responseStatus;

    @NotNull
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected IdempotencyKey() {
    }

    IdempotencyKey(String partnerCode, String idempotencyKey, String requestHash,
                   Long requestId, JsonNode responseSnapshot, Integer responseStatus,
                   Instant createdAt, Instant expiresAt) {
        this.partnerCode = Objects.requireNonNull(partnerCode, "partnerCode");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.requestHash = Objects.requireNonNull(requestHash, "requestHash");
        this.requestId = requestId;
        this.responseSnapshot = responseSnapshot;
        this.responseStatus = responseStatus;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.expiresAt = expiresAt;
    }

    public Long getId() {
        return id;
    }

    public String getPartnerCode() {
        return partnerCode;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public Long getRequestId() {
        return requestId;
    }

    public JsonNode getResponseSnapshot() {
        return responseSnapshot;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
