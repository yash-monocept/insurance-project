package com.insurance.insurancemgmt.integration.envelope;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Business context carried by every envelope, independent of the payload type.
 *
 * <p>{@code source} is the originating channel, not the sending system
 * ({@code header.source}). {@code company} is an audit assertion that must
 * match the authenticated partner; it is not identity authority.</p>
 */
public record RequestMetadata(
        @NotNull @Size(min = 1, max = 60) String source,
        @NotNull @Pattern(regexp = "^[A-Z0-9_]{2,40}$") String company,
        @NotNull @Valid Actor actor) {
}
