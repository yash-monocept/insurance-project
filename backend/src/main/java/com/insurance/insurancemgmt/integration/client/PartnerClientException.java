package com.insurance.insurancemgmt.integration.client;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;

/**
 * Failure raised by an outbound partner client call. Carries the stable
 * contract error code that the submit flow records and returns.
 */
public class PartnerClientException extends RuntimeException {

    private final IntegrationErrorCode code;

    public PartnerClientException(IntegrationErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public IntegrationErrorCode getCode() {
        return code;
    }
}
