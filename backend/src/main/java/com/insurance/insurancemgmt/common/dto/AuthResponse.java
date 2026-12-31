package com.insurance.insurancemgmt.common.dto;

public record AuthResponse(
        Long id,
        String token,
        String tokenType,
        String email,
        String role,
        String fullName,
        String mobileNumber,
        Boolean active,
        Boolean emailVerified,
        Boolean phoneVerified,
        Long expiryTime
) {
}
