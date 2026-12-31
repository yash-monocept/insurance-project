package com.insurance.integrationtest;

import com.fasterxml.jackson.databind.JsonNode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.security.PartnerAuthenticationFilter;
import com.insurance.insurancemgmt.integration.security.PartnerEnvelopeFilter;
import com.insurance.insurancemgmt.integration.security.PartnerPrincipal;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Test-only downstream endpoint outside the application component-scan package.
 * It is imported only by partner security integration tests and reports what
 * the filters established so the tests can prove authentication, replayable
 * body buffering, envelope attributes, MDC and role wiring end to end.
 */
@RestController
public class PartnerTestController {

    @PostMapping({
            "/api/partner/callbacks/claim-survey",
            "/internal/integration/callbacks/claim-survey"
    })
    public Map<String, Object> echo(@RequestBody JsonNode body, HttpServletRequest request) {
        PartnerPrincipal principal = (PartnerPrincipal) request.getAttribute(
                PartnerAuthenticationFilter.PRINCIPAL_ATTRIBUTE);
        IntegrationEnvelope envelope = (IntegrationEnvelope) request.getAttribute(
                PartnerEnvelopeFilter.ENVELOPE_ATTRIBUTE);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("path", request.getRequestURI());
        response.put("partnerCode", principal == null ? null : principal.partnerCode());
        response.put("keyId", principal == null ? null : principal.keyId());
        response.put("principalType", authentication == null || authentication.getPrincipal() == null
                ? null : authentication.getPrincipal().getClass().getSimpleName());
        response.put("authorities", authentication == null ? null : authentication.getAuthorities()
                .stream().map(GrantedAuthority::getAuthority).toList());
        response.put("envelopeMessageId", envelope == null ? null
                : envelope.header().messageId().toString());
        response.put("envelopeCorrelationId", envelope == null ? null
                : envelope.header().correlationId().toString());
        response.put("envelopeMessageType", envelope == null ? null
                : envelope.header().messageType());
        response.put("mdcCorrelationId", MDC.get(CorrelationIdFilter.MDC_KEY));
        response.put("claimNumber", body.path("request").path("payload").path("claimNumber").asText());
        response.put("surveyStatus", body.path("request").path("payload").path("surveyStatus").asText());
        return response;
    }
}
