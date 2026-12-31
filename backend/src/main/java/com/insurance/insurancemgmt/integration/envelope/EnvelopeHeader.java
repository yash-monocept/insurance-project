package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/**
 * Protocol-level envelope header shared by every message type.
 *
 * <p>Signing data (key id, signature timestamp, signature) is deliberately not
 * part of this record; it travels in transport headers or SQS message
 * attributes (ADR-0001, ADR-0003).</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EnvelopeHeader(
        @NotNull UUID messageId,
        @NotNull UUID correlationId,
        UUID causationId,
        @NotNull @Pattern(regexp = "^[A-Z][A-Z0-9_]*(\\.[A-Z0-9_]+)+$") String messageType,
        @NotNull @Pattern(regexp = "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$") String schemaVersion,
        @NotNull Instant timestamp,
        @NotNull @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,39}$") String source,
        @NotNull @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,39}$") String target,
        @NotNull @Size(min = 8, max = 128)
        @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String idempotencyKey) {
}
