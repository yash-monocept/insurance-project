package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Trust-layer authentication for partner-facing endpoints (M3).
 *
 * <p>Buffers the raw body, verifies the HMAC/timestamp/replay contract via
 * {@link PartnerRequestVerifier}, records the authenticated
 * {@link PartnerPrincipal} in the security context and continues with a
 * replayable request wrapper. Failures are written immediately as contract
 * error responses so no controller or persistence code runs for an
 * unauthenticated request.</p>
 */
public class PartnerAuthenticationFilter extends OncePerRequestFilter {

    public static final String PRINCIPAL_ATTRIBUTE =
            PartnerAuthenticationFilter.class.getName() + ".principal";

    private static final Logger log = LoggerFactory.getLogger(PartnerAuthenticationFilter.class);

    private final PartnerRequestVerifier verifier;
    private final PartnerErrorWriter errorWriter;
    private final LambdaRequestVerifier lambdaVerifier;
    private final int maxRequestBodyBytes;

    public PartnerAuthenticationFilter(PartnerRequestVerifier verifier, PartnerErrorWriter errorWriter) {
        this(verifier, errorWriter, null, IntegrationProperties.DEFAULT_MAX_REQUEST_BYTES);
    }

    public PartnerAuthenticationFilter(PartnerRequestVerifier verifier,
                                       PartnerErrorWriter errorWriter,
                                       LambdaRequestVerifier lambdaVerifier) {
        this(verifier, errorWriter, lambdaVerifier, IntegrationProperties.DEFAULT_MAX_REQUEST_BYTES);
    }

    public PartnerAuthenticationFilter(PartnerRequestVerifier verifier,
                                       PartnerErrorWriter errorWriter,
                                       LambdaRequestVerifier lambdaVerifier,
                                       int maxRequestBodyBytes) {
        this.verifier = verifier;
        this.errorWriter = errorWriter;
        this.lambdaVerifier = lambdaVerifier;
        this.maxRequestBodyBytes = maxRequestBodyBytes <= 0
                ? IntegrationProperties.DEFAULT_MAX_REQUEST_BYTES : maxRequestBodyBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        CachedBodyHttpServletRequest wrapped;
        try {
            wrapped = new CachedBodyHttpServletRequest(request, maxRequestBodyBytes);
        } catch (RequestBodyTooLargeException ex) {
            log.warn("Rejected oversized partner request: maxBytes={} method={} path={}",
                    ex.getMaxBytes(), request.getMethod(), request.getRequestURI());
            errorWriter.write(request, response, new IntegrationException(
                    IntegrationErrorCode.PAYLOAD_INVALID,
                    ex.getMessage(),
                    null,
                    List.of(new IntegrationErrorDetail("$",
                            "request body must not exceed " + ex.getMaxBytes() + " bytes"))));
            return;
        } catch (IOException ex) {
            log.warn("Could not read partner request body for {} {}", request.getMethod(), request.getRequestURI());
            errorWriter.write(request, response, new IntegrationException(
                    IntegrationErrorCode.INTERNAL_ERROR,
                    "Could not read partner request body",
                    null,
                    List.of(new IntegrationErrorDetail("$", "request body could not be read"))));
            return;
        }

        PartnerRequestVerifier.VerifiedPartnerRequest verified;
        try {
            verified = verifier.verify(
                    request.getHeader(PartnerRequestVerifier.HEADER_KEY_ID),
                    request.getHeader(PartnerRequestVerifier.HEADER_TIMESTAMP),
                    request.getHeader(PartnerRequestVerifier.HEADER_SIGNATURE),
                    wrapped.getCachedBody());
        } catch (IntegrationException ex) {
            SecurityContextHolder.clearContext();
            log.warn("Partner authentication failed: code={} method={} path={} reason={}",
                    ex.getCode(), request.getMethod(), request.getRequestURI(), ex.getMessage());
            errorWriter.write(request, response, ex);
            return;
        }

        // Internal callback path is only callable by the Lambda bridge, which
        // presents its own service credential in addition to the partner
        // signature. Fail closed if the credential is not configured.
        if (lambdaVerifier != null
                && request.getRequestURI() != null
                && request.getRequestURI().startsWith(LambdaRequestVerifier.INTERNAL_PATH_PREFIX)) {
            try {
                lambdaVerifier.verify(
                        request.getHeader(LambdaRequestVerifier.HEADER_KEY_ID),
                        request.getHeader(LambdaRequestVerifier.HEADER_TIMESTAMP),
                        request.getHeader(LambdaRequestVerifier.HEADER_SIGNATURE),
                        wrapped.getCachedBody());
            } catch (IntegrationException ex) {
                SecurityContextHolder.clearContext();
                log.warn("Lambda service authentication failed: code={} method={} path={} reason={}",
                        ex.getCode(), request.getMethod(), request.getRequestURI(), ex.getMessage());
                errorWriter.write(request, response, ex);
                return;
            }
        }

        PartnerPrincipal principal = verified.principal();
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_PARTNER")));
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        wrapped.setAttribute(PRINCIPAL_ATTRIBUTE, principal);

        log.debug("Authenticated partner {} keyId={} for {} {}",
                principal.partnerCode(), principal.keyId(), request.getMethod(), request.getRequestURI());
        filterChain.doFilter(wrapped, response);
    }
}
