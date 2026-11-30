package com.insurance.insurancemgmt.authentication.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Asks for a fresh sign-up OTP for a pending registration. */
public record OtpRequest(
        @NotBlank @Email @Size(max = 150) String email
) {
}
