package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Who initiated the action. For UI-originated messages this is derived from
 * the JWT; for callbacks it is a service identity. The body value is an audit
 * assertion and is never the source of authority (ADR-0003).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Actor(
        @NotNull ActorType type,
        @NotNull @Size(min = 1, max = 100) String id,
        @Size(max = 40) String role) {
}
