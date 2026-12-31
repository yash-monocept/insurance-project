package com.insurance.insurancemgmt.integration.envelope;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * Standard error body for partner integration endpoints, matching
 * {@code docs/contracts/partner-integration/schemas/error-response.v1.schema.json}.
 *
 * <p>The timestamp is formatted as UTC with millisecond precision so it always
 * matches the schema pattern {@code YYYY-MM-DDTHH:MM:SS(.sss)?Z} regardless of
 * the clock's nanosecond precision.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IntegrationErrorResponse(
        boolean success,
        ErrorBody error,
        @JsonFormat(shape = JsonFormat.Shape.STRING,
                pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", timezone = "UTC")
        Instant timestamp) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorBody(
            IntegrationErrorCode code,
            String message,
            boolean retryable,
            String correlationId,
            List<IntegrationErrorDetail> details) {
    }

    public static IntegrationErrorResponse from(IntegrationException exception, Instant timestamp) {
        return new IntegrationErrorResponse(
                false,
                new ErrorBody(
                        exception.getCode(),
                        exception.getMessage(),
                        exception.isRetryable(),
                        exception.getCorrelationId(),
                        exception.getDetails().isEmpty() ? null : exception.getDetails()),
                timestamp);
    }
}
