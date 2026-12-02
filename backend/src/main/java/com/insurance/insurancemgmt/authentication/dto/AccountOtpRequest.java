package com.insurance.insurancemgmt.authentication.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Asks for a verification OTP for an existing, unverified account. */
public record AccountOtpRequest(
        @NotBlank @Size(max = 150) @JsonAlias("email") String identifier,
        @NotBlank String password
) {
}
