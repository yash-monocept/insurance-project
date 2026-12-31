package com.insurance.insurancemgmt.integration.client;

/**
 * Internal result of a synchronous partner submit (M5). The partner's own DTO
 * is mapped into this type by the ACL mapper.
 */
public record PartnerSubmitResult(String partnerReference) {

    public PartnerSubmitResult {
        if (partnerReference == null || partnerReference.isBlank()) {
            throw new IllegalArgumentException("partnerReference must not be blank");
        }
    }
}
