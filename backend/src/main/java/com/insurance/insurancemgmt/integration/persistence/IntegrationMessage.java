package com.insurance.insurancemgmt.integration.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Inbound partner message persisted before business logic runs (ADR-0006).
 *
 * <p>The unique {@code (partner_code, message_id)} constraint is the message
 * level dedupe guard for redelivered SQS/Lambda deliveries; the raw JSON body
 * is kept in a JSONB compatible column for audit and replay.</p>
 */
@Entity
@Table(name = "integration_message",
        uniqueConstraints = @UniqueConstraint(name = "uk_integration_message_partner_message",
                columnNames = {"partner_code", "message_id"}),
        indexes = @Index(name = "idx_integration_message_correlation", columnList = "correlation_id"))
public class IntegrationMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @Column(name = "message_id", nullable = false, updatable = false)
    private UUID messageId;

    @NotNull
    @Size(max = 40)
    @Column(name = "partner_code", nullable = false, length = 40, updatable = false)
    private String partnerCode;

    @NotNull
    @Column(name = "correlation_id", nullable = false, updatable = false)
    private UUID correlationId;

    @Column(name = "causation_id", updatable = false)
    private UUID causationId;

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
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_payload", nullable = false, updatable = false)
    private JsonNode rawPayload;

    @NotNull
    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    protected IntegrationMessage() {
    }

    IntegrationMessage(UUID messageId, String partnerCode, UUID correlationId, UUID causationId,
                       String messageType, String schemaVersion, String idempotencyKey,
                       JsonNode rawPayload, Instant receivedAt) {
        this.messageId = Objects.requireNonNull(messageId, "messageId");
        this.partnerCode = Objects.requireNonNull(partnerCode, "partnerCode");
        this.correlationId = Objects.requireNonNull(correlationId, "correlationId");
        this.causationId = causationId;
        this.messageType = Objects.requireNonNull(messageType, "messageType");
        this.schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.rawPayload = Objects.requireNonNull(rawPayload, "rawPayload");
        this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
    }

    public Long getId() {
        return id;
    }

    public UUID getMessageId() {
        return messageId;
    }

    public String getPartnerCode() {
        return partnerCode;
    }

    public UUID getCorrelationId() {
        return correlationId;
    }

    public UUID getCausationId() {
        return causationId;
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

    public JsonNode getRawPayload() {
        return rawPayload;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
