package com.insurance.insurancemgmt.integration.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Puts the business correlation id into SLF4J MDC for the duration of every
 * request and mirrors it in the {@code X-Correlation-Id} response header
 * (ADR-0002, M4).
 *
 * <p>A valid incoming header is reused (normalised to lowercase); a missing or
 * malformed value is replaced with a generated UUID so log lines always carry
 * a well-formed correlation id and client input never reaches logs or headers
 * unchecked. The previous MDC value is restored in a {@code finally} block so
 * pooled threads never leak correlation ids between requests.</p>
 */
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";
    public static final String ATTRIBUTE = CorrelationIdFilter.class.getName() + ".correlationId";

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String previous = MDC.get(MDC_KEY);
        String correlationId = validCorrelationId(request.getHeader(HEADER));
        if (correlationId == null) {
            correlationId = UUID.randomUUID().toString();
        }
        try {
            MDC.put(MDC_KEY, correlationId);
            request.setAttribute(ATTRIBUTE, correlationId);
            response.setHeader(HEADER, correlationId);
            filterChain.doFilter(request, response);
        } finally {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        }
    }

    /**
     * Returns the canonical lowercase UUID when {@code candidate} is a valid
     * UUID v1-v8, otherwise {@code null}.
     */
    public static String validCorrelationId(String candidate) {
        if (candidate == null) {
            return null;
        }
        String trimmed = candidate.trim();
        if (!UUID_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }
}
