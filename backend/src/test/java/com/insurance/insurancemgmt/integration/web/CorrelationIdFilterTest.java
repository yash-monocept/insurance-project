package com.insurance.insurancemgmt.integration.web;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CorrelationIdFilterTest {

    private static final String CORRELATION = "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d";
    private static final String UUID_V4_PATTERN =
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$";

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void reusesAndNormalizesValidIncomingCorrelationId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/plans");
        request.addHeader(CorrelationIdFilter.HEADER, "  " + CORRELATION.toUpperCase() + "  ");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> duringChain = new AtomicReference<>();
        AtomicReference<String> attributeDuringChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            duringChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));
            attributeDuringChain.set((String) req.getAttribute(CorrelationIdFilter.ATTRIBUTE));
        });

        assertThat(duringChain.get()).isEqualTo(CORRELATION);
        assertThat(attributeDuringChain.get()).isEqualTo(CORRELATION);
        assertThat(request.getAttribute(CorrelationIdFilter.ATTRIBUTE)).isEqualTo(CORRELATION);
        assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void generatesCorrelationIdWhenHeaderMissingOrMalformed() throws Exception {
        for (String header : new String[]{null, "", "not-a-uuid", "00000000-0000-0000-0000-000000000000"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks");
            if (header != null) {
                request.addHeader(CorrelationIdFilter.HEADER, header);
            }
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, (req, res) -> {
            });

            String generated = response.getHeader(CorrelationIdFilter.HEADER);
            assertThat(generated).matches(UUID_V4_PATTERN);
            assertThat(UUID.fromString(generated)).isNotNull();
            assertThat(request.getAttribute(CorrelationIdFilter.ATTRIBUTE)).isEqualTo(generated);
            assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        }
    }

    @Test
    void restoresPreviousMdcValueAfterSuccessfulRequest() throws Exception {
        MDC.put(CorrelationIdFilter.MDC_KEY, "outer-correlation");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/plans");
        request.addHeader(CorrelationIdFilter.HEADER, CORRELATION);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
                assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isEqualTo(CORRELATION));

        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isEqualTo("outer-correlation");
    }

    @Test
    void restoresMdcEvenWhenDownstreamChainThrows() {
        MDC.put(CorrelationIdFilter.MDC_KEY, "outer-correlation");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/plans");
        request.addHeader(CorrelationIdFilter.HEADER, CORRELATION);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isEqualTo(CORRELATION);
            throw new ServletException("downstream failure");
        })).isInstanceOf(ServletException.class);

        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isEqualTo("outer-correlation");
        assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION);
    }

    @Test
    void clearsMdcWhenThereWasNoPreviousValueAndChainThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/plans");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw new IOException("boom");
        })).isInstanceOf(IOException.class);

        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isNotBlank();
    }

    @Test
    void validCorrelationIdAcceptsOnlyCanonicalUuidForms() {
        assertThat(CorrelationIdFilter.validCorrelationId(null)).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("6f1d2c3b4a594e7b8c0d1e2f3a4b5c6d")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("00000000-0000-0000-0000-000000000000")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("6f1d2c3b-4a59-4e7b-0c0d-1e2f3a4b5c6d")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("6f1d2c3b-4a59-4e7b-c0d0-1e2f3a4b5c6d")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId("6f1d2c3b-4a59-0e7b-8c0d-1e2f3a4b5c6d")).isNull();
        assertThat(CorrelationIdFilter.validCorrelationId(CORRELATION)).isEqualTo(CORRELATION);
        assertThat(CorrelationIdFilter.validCorrelationId(" " + CORRELATION.toUpperCase() + " "))
                .isEqualTo(CORRELATION);
        assertThat(CorrelationIdFilter.validCorrelationId("018f3f7e-8c1a-7b2d-9e4f-1a2b3c4d5e6f"))
                .isEqualTo("018f3f7e-8c1a-7b2d-9e4f-1a2b3c4d5e6f");
    }
}
