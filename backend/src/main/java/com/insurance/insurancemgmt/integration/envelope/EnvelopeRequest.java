package com.insurance.insurancemgmt.integration.envelope;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record EnvelopeRequest(
        @NotNull @Valid RequestMetadata metadata,
        @NotNull @Valid IntegrationPayload payload) {
}
