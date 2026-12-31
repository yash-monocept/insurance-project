package com.insurance.insurancemgmt.integration.envelope;

import java.util.List;

/**
 * Failure raised while validating or processing a partner integration message.
 * Carries the stable contract error code plus optional field details and the
 * correlation id (when it could be extracted from the message).
 */
public class IntegrationException extends RuntimeException {

    private final IntegrationErrorCode code;
    private final String correlationId;
    private final List<IntegrationErrorDetail> details;

    public IntegrationException(IntegrationErrorCode code, String message) {
        this(code, message, null, List.of());
    }

    public IntegrationException(IntegrationErrorCode code, String message, String correlationId) {
        this(code, message, correlationId, List.of());
    }

    public IntegrationException(IntegrationErrorCode code, String message,
                                String correlationId, List<IntegrationErrorDetail> details) {
        super(message);
        this.code = code;
        this.correlationId = correlationId;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public IntegrationErrorCode getCode() {
        return code;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public List<IntegrationErrorDetail> getDetails() {
        return details;
    }

    public boolean isRetryable() {
        return code.retryable();
    }
}
