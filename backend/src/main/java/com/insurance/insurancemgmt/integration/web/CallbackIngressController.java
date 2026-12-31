package com.insurance.insurancemgmt.integration.web;

import com.insurance.insurancemgmt.common.dto.ApiResponse;
import com.insurance.insurancemgmt.integration.web.dto.CallbackResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Partner callback ingress endpoint (M7, ADR-0004).
 *
 * <p>Protected by the partner security chain (M3) matched to
 * {@code /internal/integration/**}. Requires {@code ROLE_PARTNER}. Returns the
 * existing {@link ApiResponse} wrapper for consistency with /api/** endpoints.
 */
@RestController
@RequestMapping("/internal/integration")
@ConditionalOnProperty(name = "app.integration.enabled", havingValue = "true")
public class CallbackIngressController {

    private final CallbackIngressService callbackService;

    public CallbackIngressController(CallbackIngressService callbackService) {
        this.callbackService = callbackService;
    }

    @PostMapping("/callbacks")
    @PreAuthorize("hasRole('PARTNER')")
    public ResponseEntity<ApiResponse<CallbackResponse>> receiveCallback(
            @RequestBody(required = false) byte[] rawBody,
            Authentication authentication) {
        CallbackIngressService.CallbackOutcome outcome =
                callbackService.handleCallback(
                        rawBody == null ? new byte[0] : rawBody, authentication);
        return ResponseEntity.status(outcome.status())
                .body(ApiResponse.success("Callback processed", outcome.response()));
    }
}
