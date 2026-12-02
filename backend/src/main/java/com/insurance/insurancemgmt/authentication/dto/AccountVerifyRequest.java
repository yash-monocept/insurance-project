package com.insurance.insurancemgmt.authentication.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * OTP submitted by an unverified user. The password is required again so an
 * OTP cannot be used by someone who does not know the account credentials.
 */
public record AccountVerifyRequest(
        @NotBlank @Size(max = 150) @JsonAlias("email") String identifier,
        @NotBlank String password,
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "OTP must be 6 digits") String otpCode
) {
}
