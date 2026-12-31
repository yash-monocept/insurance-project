package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.common.dto.ApiResponse;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.security.CachedBodyHttpServletRequest;
import com.insurance.insurancemgmt.integration.security.RequestBodyTooLargeException;
import com.insurance.insurancemgmt.integration.web.dto.SubmitClaimSurveyResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/**
 * UI-facing submit endpoint (M5, ADR-0004). Requires a valid JWT for
 * {@code CUSTOMER}, {@code AGENT} or {@code ADMIN} and returns the existing
 * {@link ApiResponse} wrapper with {@code 202 Accepted}. The raw body is read
 * with the M12 size bound before envelope validation.
 */
@RestController
@RequestMapping("/api/integration")
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class IntegrationSubmitController {

    private final SubmitClaimSurveyService submitService;
    private final int maxRequestBytes;

    public IntegrationSubmitController(SubmitClaimSurveyService submitService,
                                       IntegrationProperties properties) {
        this.submitService = submitService;
        this.maxRequestBytes = properties.maxRequestBytes();
    }

    @PostMapping("/claim-surveys")
    @PreAuthorize("hasAnyRole('ADMIN', 'AGENT', 'CUSTOMER')")
    public ResponseEntity<ApiResponse<SubmitClaimSurveyResponse>> submitClaimSurvey(
            HttpServletRequest request,
            Authentication authentication) {
        byte[] rawBody;
        try {
            rawBody = CachedBodyHttpServletRequest.readBounded(request.getInputStream(), maxRequestBytes);
        } catch (RequestBodyTooLargeException ex) {
            throw oversized(ex);
        } catch (IOException ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.INTERNAL_ERROR,
                    "Could not read request body",
                    null,
                    List.of(new IntegrationErrorDetail("$", "request body could not be read")));
        }
        SubmitClaimSurveyService.SubmitOutcome outcome =
                submitService.submit(rawBody == null ? new byte[0] : rawBody, authentication);
        return ResponseEntity.status(outcome.status())
                .header(CorrelationIdFilter.HEADER, outcome.response().correlationId())
                .body(ApiResponse.success("Claim survey request submitted", outcome.response()));
    }

    private IntegrationException oversized(RequestBodyTooLargeException ex) {
        return new IntegrationException(
                IntegrationErrorCode.PAYLOAD_INVALID,
                ex.getMessage(),
                null,
                List.of(new IntegrationErrorDetail("$",
                        "request body must not exceed " + ex.getMaxBytes() + " bytes")));
    }
}
