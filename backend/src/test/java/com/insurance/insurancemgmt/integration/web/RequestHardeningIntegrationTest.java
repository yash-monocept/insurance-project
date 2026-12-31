package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import com.insurance.insurancemgmt.integration.security.PartnerRequestVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * M12 request-hardening checks over the real security chains: oversized
 * bodies are rejected as contract {@code PAYLOAD_INVALID} errors on both the
 * JWT submit endpoint and the HMAC partner callback chain.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:request_hardening_test;MODE=PostgreSQL;"
                + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test"
})
@AutoConfigureMockMvc
class RequestHardeningIntegrationTest {

    private static final int DEFAULT_LIMIT = 65_536;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PartnerHmacSigner signer;
    @Autowired private Clock clock;

    @Test
    void oversizedSubmitBodyIsRejectedAsPayloadInvalid() throws Exception {
        String token = adminToken();
        String oversized = "{\"padding\":\"" + "x".repeat(DEFAULT_LIMIT) + "\"}";
        assertThat(oversized.length()).isGreaterThan(DEFAULT_LIMIT);

        MvcResult result = mockMvc.perform(post("/api/integration/claim-surveys")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        JsonNode error = body.path("error");
        assertThat(body.path("success").asBoolean()).isFalse();
        assertThat(error.path("code").asText()).isEqualTo("PAYLOAD_INVALID");
        assertThat(error.path("message").asText()).contains(String.valueOf(DEFAULT_LIMIT));
        assertThat(error.path("details").toString())
                .contains("request body must not exceed " + DEFAULT_LIMIT + " bytes");
    }

    @Test
    void oversizedSignedPartnerCallbackIsRejectedBeforeSignatureOrEnvelopeProcessing() throws Exception {
        byte[] oversized = new byte[DEFAULT_LIMIT + 1];
        Arrays.fill(oversized, (byte) 'x');
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String signature = signer.sign("active-secret-for-test", timestamp, oversized);

        MvcResult result = mockMvc.perform(post("/api/partner/callbacks/claim-survey")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized)
                        .header(PartnerRequestVerifier.HEADER_KEY_ID, "xbank-2026-01")
                        .header(PartnerRequestVerifier.HEADER_TIMESTAMP, timestamp)
                        .header(PartnerRequestVerifier.HEADER_SIGNATURE, signature))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        JsonNode error = body.path("error");
        assertThat(error.path("code").asText()).isEqualTo("PAYLOAD_INVALID");
        assertThat(error.path("message").asText()).contains(String.valueOf(DEFAULT_LIMIT));
        assertThat(error.path("details").toString())
                .contains("request body must not exceed " + DEFAULT_LIMIT + " bytes");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(
                                Map.of("identifier", "admin@insurance.com", "password", "Admin@123"))))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        return body.path("data").path("token").asText();
    }
}
