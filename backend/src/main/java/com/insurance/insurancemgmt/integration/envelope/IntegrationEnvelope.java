package com.insurance.insurancemgmt.integration.envelope;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * Contract envelope: transport header + business context + typed payload.
 */
public record IntegrationEnvelope(
        @NotNull @Valid EnvelopeHeader header,
        @NotNull @Valid EnvelopeRequest request) {
}
