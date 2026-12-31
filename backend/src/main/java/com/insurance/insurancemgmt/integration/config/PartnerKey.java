package com.insurance.insurancemgmt.integration.config;

/**
 * Resolved partner signing credential: an enabled partner plus the configured
 * secret for a specific key id. Instances are short-lived and never logged;
 * {@link #toString()} masks the secret.
 */
public record PartnerKey(Partner partner, String keyId, String secret) {

    public PartnerKey {
        if (partner == null) {
            throw new IllegalArgumentException("partner is required");
        }
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId is required");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("secret is required");
        }
    }

    public String partnerCode() {
        return partner.getCode();
    }

    @Override
    public String toString() {
        return "PartnerKey[partner=" + partner.getCode()
                + ", keyId=" + keyId
                + ", secret=***]";
    }
}
