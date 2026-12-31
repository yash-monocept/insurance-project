package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorResponse;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.security.PartnerErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps {@link IntegrationException} raised by integration MVC controllers to
 * the contract {@code error-response.v1} body (M5/M7), reusing the same
 * correlation resolution as the partner security chain. Scoped to the
 * integration web package and gated by the integration feature flag.
 */
@RestControllerAdvice(basePackages = {
        "com.insurance.insurancemgmt.integration.web"
})
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationExceptionHandler {

    private final PartnerErrorWriter errorWriter;

    public IntegrationExceptionHandler(PartnerErrorWriter errorWriter) {
        this.errorWriter = errorWriter;
    }

    @ExceptionHandler(IntegrationException.class)
    public ResponseEntity<IntegrationErrorResponse> handleIntegrationException(
            IntegrationException exception, HttpServletRequest request) {
        IntegrationErrorResponse body = errorWriter.buildResponseBody(request, exception);
        String correlationId = body.error().correlationId();
        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(exception.getCode().httpStatus())
                .contentType(MediaType.APPLICATION_JSON);
        if (correlationId != null) {
            builder.header(CorrelationIdFilter.HEADER, correlationId);
        }
        return builder.body(body);
    }
}
