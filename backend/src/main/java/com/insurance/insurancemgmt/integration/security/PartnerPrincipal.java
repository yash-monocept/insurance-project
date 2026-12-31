package com.insurance.insurancemgmt.integration.security;

import java.time.Instant;

/**
 * Authenticated partner principal established from a verified HMAC request.
 * The partner code comes from the registered key, never from the JSON body.
 */
public record PartnerPrincipal(String partnerCode, String keyId, Instant timestamp) {

    public PartnerPrincipal {
        if (partnerCode == null || partnerCode.isBlank()) {
            throw new IllegalArgumentException("partnerCode is required");
        }
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId is required");
        }
        if (timestamp == null) {
            throw new IllegalArgumentException("timestamp is required");
        }
    }
}
