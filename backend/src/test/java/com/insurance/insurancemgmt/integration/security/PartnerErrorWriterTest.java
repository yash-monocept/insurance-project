package com.insurance.insurancemgmt.integration.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;
import com.insurance.insurancemgmt.integration.support.MutableClock;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartnerErrorWriterTest {

    private static final Instant NOW = Instant.parse("2026-12-30T10:15:30.123456789Z");
    private static final String TIMESTAMP_PATTERN =
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?Z$";
    private static final String CORRELATION = "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d";

    private final ObjectMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .build();
    private final MutableClock clock = new MutableClock(NOW);
    private final PartnerErrorWriter writer = new PartnerErrorWriter(mapper, clock);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void writesContractErrorBodyWithMatchingStatusAndHeaders() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks");
        MockHttpServletResponse response = new MockHttpServletResponse();
        IntegrationException exception = new IntegrationException(
                IntegrationErrorCode.SIGNATURE_INVALID,
                "Partner request signature is invalid",
                CORRELATION.toUpperCase(),
                List.of(new IntegrationErrorDetail("X-Partner-Signature", "missing or invalid")));

        writer.write(request, response, exception);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getCharacterEncoding()).isEqualTo("UTF-8");
        assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION);

        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("success").isBoolean()).isTrue();
        assertThat(body.path("success").asBoolean()).isFalse();
        assertThat(body.path("error").path("code").asText()).isEqualTo("SIGNATURE_INVALID");
        assertThat(body.path("error").path("message").asText())
                .isEqualTo("Partner request signature is invalid");
        assertThat(body.path("error").path("retryable").asBoolean()).isFalse();
        assertThat(body.path("error").path("correlationId").asText()).isEqualTo(CORRELATION);
        assertThat(body.path("error").path("details")).hasSize(1);
        assertThat(body.path("error").path("details").get(0).path("field").asText())
                .isEqualTo("X-Partner-Signature");
        assertThat(body.path("error").path("details").get(0).path("issue").asText())
                .isEqualTo("missing or invalid");
        assertThat(body.path("timestamp").asText()).isEqualTo("2026-12-30T10:15:30.123Z");
        assertThat(body.path("timestamp").asText()).matches(TIMESTAMP_PATTERN);
        assertThat(body.size()).isEqualTo(3);
    }

    @Test
    void omitsOptionalDetailAndUsesMdcWhenExceptionCarriesNoCorrelation() throws Exception {
        MDC.put(CorrelationIdFilter.MDC_KEY, CORRELATION);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/integration/callback");
        MockHttpServletResponse response = new MockHttpServletResponse();
        IntegrationException exception = new IntegrationException(
                IntegrationErrorCode.TIMESTAMP_SKEW, "Partner request timestamp is outside the allowed window");

        writer.write(request, response, exception);

        assertThat(response.getStatus()).isEqualTo(401);
        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("error").path("correlationId").asText()).isEqualTo(CORRELATION);
        assertThat(body.path("error").has("details")).isFalse();
        assertThat(body.path("error").path("retryable").asBoolean()).isFalse();
        assertThat(body.path("timestamp").asText()).matches(TIMESTAMP_PATTERN);
    }

    @Test
    void ignoresMalformedExceptionCorrelationAndFallsBackToRequestHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks");
        request.addHeader(CorrelationIdFilter.HEADER, CORRELATION.toUpperCase());
        MockHttpServletResponse response = new MockHttpServletResponse();
        IntegrationException exception = new IntegrationException(
                IntegrationErrorCode.PROCESSING_FAILED,
                "Unexpected failure",
                "not-a-uuid",
                List.of());

        writer.write(request, response, exception);

        assertThat(response.getStatus()).isEqualTo(500);
        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("error").path("correlationId").asText()).isEqualTo(CORRELATION);
        assertThat(body.path("error").path("retryable").asBoolean()).isTrue();
        assertThat(body.path("error").path("code").asText()).isEqualTo("PROCESSING_FAILED");
    }

    @Test
    void omitsCorrelationWhenNoValidSourceExists() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks");
        request.addHeader(CorrelationIdFilter.HEADER, "invalid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        IntegrationException exception = new IntegrationException(
                IntegrationErrorCode.UNKNOWN_PARTNER, "Unknown partner");

        writer.write(request, response, exception);

        assertThat(response.getHeader(CorrelationIdFilter.HEADER)).isNull();
        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("error").has("correlationId")).isFalse();
        assertThat(body.path("error").has("details")).isFalse();
    }

    @Test
    void formatsEveryTimestampWithSchemaCompliantUtcPrecision() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        clock.set(Instant.parse("2026-12-30T23:59:59Z"));

        writer.write(new MockHttpServletRequest(), response,
                new IntegrationException(IntegrationErrorCode.INVALID_ENVELOPE, "bad envelope"));

        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("timestamp").asText()).isEqualTo("2026-12-30T23:59:59.000Z");
        assertThat(body.path("timestamp").asText()).matches(TIMESTAMP_PATTERN);
    }

    @Test
    void rejectsNullDependencies() {
        assertThatThrownBy(() -> new PartnerErrorWriter(null, clock))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new PartnerErrorWriter(mapper, null))
                .isInstanceOf(NullPointerException.class);
    }
}
