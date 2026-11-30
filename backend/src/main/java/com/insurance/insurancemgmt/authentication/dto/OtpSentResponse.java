package com.insurance.insurancemgmt.authentication.dto;

public record OtpSentResponse(
        String email,
        String mobileNumber,
        String message,
        Integer otpExpiryMinutes
) {
}
