package com.insurance.insurancemgmt.integration.persistence;

import java.util.UUID;

/**
 * Raised when an integration request cannot be found by correlation id.
 */
public class IntegrationRequestNotFoundException extends RuntimeException {

    public IntegrationRequestNotFoundException(UUID correlationId) {
        super("Integration request not found for correlationId " + correlationId);
    }
}
