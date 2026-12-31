package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One business integration transaction, keyed by {@code correlationId}
 * (ADR-0002, ADR-0006). Raw outbound request JSON is stored in a JSONB
 * compatible column; {@code @Version} is a second optimistic guard alongside
 * the compare-and-set status update in {@link IntegrationRequestService}.
 */
@Entity
@Table(name = "integration_request",
        uniqueConstraints = @UniqueConstraint(name = "uk_integration_request_correlation",
                columnNames = "correlation_id"),
        indexes = {
                @Index(name = "idx_integration_request_status", columnList = "status"),
                @Index(name = "idx_integration_request_partner", columnList = "partner_code")
        })
public class IntegrationRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @Column(name = "correlation_id", nullable = false, updatable = false)
    private UUID correlationId;

    @NotNull
    @Column(name = "request_message_id", nullable = false, updatable = false)
    private UUID requestMessageId;

    @NotNull
    @Size(max = 40)
    @Column(name = "partner_code", nullable = false, length = 40, updatable = false)
    private String partnerCode;

    @NotNull
    @Size(max = 80)
    @Column(name = "message_type", nullable = false, length = 80, updatable = false)
    private String messageType;

    @NotNull
    @Size(max = 20)
    @Column(name = "schema_version", nullable = false, length = 20, updatable = false)
    private String schemaVersion;

    @NotNull
    @Size(min = 8, max = 128)
    @Column(name = "idempotency_key", nullable = false, length = 128, updatable = false)
    private String idempotencyKey;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private IntegrationStatus status = IntegrationStatus.RECEIVED;

    @NotNull
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_payload", nullable = false, updatable = false)
    private JsonNode requestPayload;

    /**
     * Authenticated user id recorded from the submitted envelope actor (M10
     * ownership). Nullable for legacy rows and test-only fixtures created from
     * payload data alone.
     */
    @Column(name = "actor_id", updatable = false)
    private Long actorId;

    @Size(max = 20)
    @Column(name = "actor_role", length = 20, updatable = false)
    private String actorRole;

    @Size(max = 60)
    @Column(name = "metadata_source", length = 60, updatable = false)
    private String metadataSource;

    @Size(max = 100)
    @Column(name = "partner_reference", length = 100)
    private String partnerReference;

    @Size(max = 60)
    @Column(name = "failure_code", length = 60)
    private String failureCode;

    @Size(max = 500)
    @Column(name = "failure_message", length = 500)
    private String failureMessage;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @NotNull
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @NotNull
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected IntegrationRequest() {
    }

    public IntegrationRequest(UUID correlationId, UUID requestMessageId, String partnerCode,
                       String messageType, String schemaVersion, String idempotencyKey,
                       JsonNode requestPayload, Instant createdAt) {
        this(correlationId, requestMessageId, partnerCode, messageType, schemaVersion,
                idempotencyKey, requestPayload, createdAt, null, null, null);
    }

    public IntegrationRequest(UUID correlationId, UUID requestMessageId, String partnerCode,
                       String messageType, String schemaVersion, String idempotencyKey,
                       JsonNode requestPayload, Instant createdAt,
                       Long actorId, String actorRole, String metadataSource) {
        this.correlationId = Objects.requireNonNull(correlationId, "correlationId");
        this.requestMessageId = Objects.requireNonNull(requestMessageId, "requestMessageId");
        this.partnerCode = Objects.requireNonNull(partnerCode, "partnerCode");
        this.messageType = Objects.requireNonNull(messageType, "messageType");
        this.schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.requestPayload = Objects.requireNonNull(requestPayload, "requestPayload");
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.metadataSource = metadataSource;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = createdAt;
        this.status = IntegrationStatus.RECEIVED;
    }

    public Long getId() {
        return id;
    }

    public UUID getCorrelationId() {
        return correlationId;
    }

    public UUID getRequestMessageId() {
        return requestMessageId;
    }

    public String getPartnerCode() {
        return partnerCode;
    }

    public String getMessageType() {
        return messageType;
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public IntegrationStatus getStatus() {
        return status;
    }

    public JsonNode getRequestPayload() {
        return requestPayload;
    }

    public Long getActorId() {
        return actorId;
    }

    public String getActorRole() {
        return actorRole;
    }

    public String getMetadataSource() {
        return metadataSource;
    }

    public String getPartnerReference() {
        return partnerReference;
    }

    public String getFailureCode() {
        return failureCode;
    }

    public String getFailureMessage() {
        return failureMessage;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }
}
