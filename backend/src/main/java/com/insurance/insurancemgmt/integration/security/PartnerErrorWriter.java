package com.insurance.insurancemgmt.integration.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorResponse;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Writes an {@link IntegrationException} as the contract
 * {@code error-response.v1} JSON body with the matching HTTP status.
 */
public class PartnerErrorWriter {

    private final ObjectMapper objectMapper;
    private final Clock clock;

    public PartnerErrorWriter(ObjectMapper objectMapper, Clock clock) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void write(HttpServletRequest request, HttpServletResponse response,
                      IntegrationException exception) throws IOException {
        String correlationId = resolveCorrelationId(request, exception);
        IntegrationErrorResponse body = buildBody(exception, correlationId);

        response.setStatus(exception.getCode().httpStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (correlationId != null) {
            response.setHeader(CorrelationIdFilter.HEADER, correlationId);
        }
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    /**
     * Builds the contract error body with the same correlation resolution used
     * by the partner security chain (reused by MVC exception advice in M5/M7).
     */
    public IntegrationErrorResponse buildResponseBody(HttpServletRequest request,
                                                      IntegrationException exception) {
        return buildBody(exception, resolveCorrelationId(request, exception));
    }

    private IntegrationErrorResponse buildBody(IntegrationException exception, String correlationId) {
        return new IntegrationErrorResponse(
                false,
                new IntegrationErrorResponse.ErrorBody(
                        exception.getCode(),
                        exception.getMessage(),
                        exception.isRetryable(),
                        correlationId,
                        exception.getDetails().isEmpty() ? null : exception.getDetails()),
                clock.instant());
    }

    public String resolveCorrelationId(HttpServletRequest request, IntegrationException exception) {
        String fromException = CorrelationIdFilter.validCorrelationId(exception.getCorrelationId());
        if (fromException != null) {
            return fromException;
        }
        String fromMdc = CorrelationIdFilter.validCorrelationId(MDC.get(CorrelationIdFilter.MDC_KEY));
        if (fromMdc != null) {
            return fromMdc;
        }
        if (request == null) {
            return null;
        }
        Object attribute = request.getAttribute(CorrelationIdFilter.ATTRIBUTE);
        if (attribute instanceof String attributeCorrelationId) {
            String fromAttribute = CorrelationIdFilter.validCorrelationId(attributeCorrelationId);
            if (fromAttribute != null) {
                return fromAttribute;
            }
        }
        return CorrelationIdFilter.validCorrelationId(request.getHeader(CorrelationIdFilter.HEADER));
    }
}
