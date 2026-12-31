package com.insurance.insurancemgmt.integration.envelope;

import java.util.Arrays;
import java.util.Optional;

/**
 * Stable business error codes for the partner integration contract.
 *
 * <p>These names are part of the wire contract (see
 * {@code docs/contracts/partner-integration/schemas/error-response.v1.schema.json})
 * and must not be renamed without a new schema major version.</p>
 */
public enum IntegrationErrorCode {

    INVALID_ENVELOPE(400, false),
    UNSUPPORTED_SCHEMA_VERSION(400, false),
    UNKNOWN_MESSAGE_TYPE(400, false),
    UNKNOWN_PARTNER(401, false),
    SIGNATURE_INVALID(401, false),
    TIMESTAMP_SKEW(401, false),
    REPLAY_DETECTED(401, false),
    IDENTITY_MISMATCH(403, false),
    PAYLOAD_INVALID(400, false),
    DUPLICATE_REQUEST(409, false),
    PARTNER_UNAVAILABLE(503, true),
    TIMEOUT_EXCEEDED(504, false),
    PROCESSING_FAILED(500, true),
    INTERNAL_ERROR(500, true);

    private final int httpStatus;
    private final boolean retryable;

    IntegrationErrorCode(int httpStatus, boolean retryable) {
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return retryable;
    }

    public static Optional<IntegrationErrorCode> fromWire(String value) {
        if (value == null) {
            return Optional.empty();
        }
        return Arrays.stream(values())
                .filter(code -> code.name().equals(value))
                .findFirst();
    }

    /**
     * Resolves a wire code, falling back to {@link #INTERNAL_ERROR} for an
     * unknown or malformed code (for example when parsing an error response
     * that does not match the contract).
     */
    public static IntegrationErrorCode fromWireOrInternal(String value) {
        return fromWire(value).orElse(INTERNAL_ERROR);
    }
}
