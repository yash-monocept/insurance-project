package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.envelope.EnvelopeValidator;
import com.insurance.insurancemgmt.integration.envelope.IntegrationEnvelope;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Structure + identity guard for authenticated partner requests (M3).
 *
 * <p>Runs after {@link PartnerAuthenticationFilter} so the validation order
 * stays Trust -> Structure -> Identity (PARTNER_INTEGRATION.md section 5).
 * The validated envelope and authenticated partner are exposed as request
 * attributes so M5/M7 controllers do not parse the body again.</p>
 */
public class PartnerEnvelopeFilter extends OncePerRequestFilter {

    public static final String ENVELOPE_ATTRIBUTE =
            PartnerEnvelopeFilter.class.getName() + ".envelope";

    private static final Logger log = LoggerFactory.getLogger(PartnerEnvelopeFilter.class);

    private final EnvelopeValidator envelopeValidator;
    private final PartnerIdentityVerifier identityVerifier;
    private final PartnerErrorWriter errorWriter;

    public PartnerEnvelopeFilter(EnvelopeValidator envelopeValidator,
                                 PartnerIdentityVerifier identityVerifier,
                                 PartnerErrorWriter errorWriter) {
        this.envelopeValidator = envelopeValidator;
        this.identityVerifier = identityVerifier;
        this.errorWriter = errorWriter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!(request instanceof CachedBodyHttpServletRequest cachedBody)) {
            errorWriter.write(request, response, new IntegrationException(
                    IntegrationErrorCode.INTERNAL_ERROR,
                    "Partner request body was not buffered for validation",
                    null,
                    List.of(new IntegrationErrorDetail("$", "internal request wrapper is missing"))));
            return;
        }
        Object attribute = request.getAttribute(PartnerAuthenticationFilter.PRINCIPAL_ATTRIBUTE);
        if (!(attribute instanceof PartnerPrincipal principal)) {
            errorWriter.write(request, response, new IntegrationException(
                    IntegrationErrorCode.SIGNATURE_INVALID,
                    "Partner authentication is required"));
            return;
        }

        IntegrationEnvelope envelope;
        try {
            envelope = envelopeValidator.validate(cachedBody.getCachedBody());
            identityVerifier.verify(principal.partnerCode(), envelope);
        } catch (IntegrationException ex) {
            log.warn("Partner envelope rejected: code={} partner={} method={} path={} reason={}",
                    ex.getCode(), principal.partnerCode(), request.getMethod(),
                    request.getRequestURI(), ex.getMessage());
            errorWriter.write(request, response, ex);
            return;
        }

        String correlationId = envelope.header().correlationId().toString();
        String previousCorrelationId = MDC.get(CorrelationIdFilter.MDC_KEY);
        MDC.put(CorrelationIdFilter.MDC_KEY, correlationId);
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, correlationId);
        if (!response.isCommitted()) {
            response.setHeader(CorrelationIdFilter.HEADER, correlationId);
        }
        request.setAttribute(ENVELOPE_ATTRIBUTE, envelope);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // Do not rely solely on CorrelationIdFilter to clean up the MDC if
            // this filter is ever composed into a different chain in tests or
            // future servlet wiring.
            if (previousCorrelationId == null) {
                MDC.remove(CorrelationIdFilter.MDC_KEY);
            } else {
                MDC.put(CorrelationIdFilter.MDC_KEY, previousCorrelationId);
            }
        }
    }
}
