package com.insurance.insurancemgmt.authentication.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Sign-in credentials. {@code identifier} is either the registered email
 * address or the registered mobile number. The legacy {@code email} field is
 * still accepted as an alias so older clients keep working.
 */
public record LoginRequest(
        @NotBlank @Size(max = 150) @JsonAlias("email") String identifier,
        @NotBlank String password
) {
}
