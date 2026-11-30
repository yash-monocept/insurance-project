package com.insurance.insurancemgmt.authentication.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** OTP submitted by a signed-in user verifying their existing account. */
public record AccountVerifyRequest(
        @NotBlank @Pattern(regexp = "^[0-9]{6}$", message = "OTP must be 6 digits") String otpCode
) {
}
