package com.insurance.insurancemgmt.integration.config;

/**
 * Authentication scheme configured per partner. HMAC-SHA256 is the v1 default
 * (ADR-0003); other schemes can be added per partner without changing the
 * envelope.
 */
public enum PartnerAuthType {
    HMAC_SHA256
}
