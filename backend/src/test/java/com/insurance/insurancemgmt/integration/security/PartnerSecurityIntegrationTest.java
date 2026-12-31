package com.insurance.insurancemgmt.integration.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.integrationtest.PartnerTestController;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * End-to-end M3 proof through the real security filter chain and MockMvc: the
 * partner chain verifies HMAC, timestamp and replay before envelope/identity
 * validation, exposes a replayable body and validated envelope to controllers,
 * returns the contract error envelope for every trust failure, and leaves the
 * existing JWT chain untouched.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:partner_security_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        "XBANK_NEXT_KEY_ID=xbank-2026-02",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test",
        "XBANK_NEXT_KEY_SECRET=next-secret-for-test"
})
@AutoConfigureMockMvc
@Import(PartnerTestController.class)
class PartnerSecurityIntegrationTest {

    private static final String ACTIVE_KEY_ID = "xbank-2026-01";
    private static final String NEXT_KEY_ID = "xbank-2026-02";
    private static final String ACTIVE_SECRET = "active-secret-for-test";
    private static final String NEXT_SECRET = "next-secret-for-test";
    private static final String PARTNER_PATH = "/api/partner/callbacks/claim-survey";
    private static final String INTERNAL_PATH = "/internal/integration/callbacks/claim-survey";
    private static final String LAMBDA_KEY_ID = "lambda-test-key";
    private static final String LAMBDA_SECRET = "lambda-test-secret";
    private static final String CORRELATION_ID = "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d";
    private static final String MESSAGE_ID = "2c3d4e5f-6071-4b82-9c93-a4b5c6d7e8f9";
    private static final String TIMESTAMP_PATTERN =
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?Z$";
    private static final String UUID_PATTERN =
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$";
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PartnerHmacSigner signer;
    @Autowired private Clock clock;

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void validPartnerCallbackExposesReplayableBodyPrincipalEnvelopeAndCorrelationId() throws Exception {
        byte[] body = validBody();
        Signed signed = sign(body, ACTIVE_KEY_ID, ACTIVE_SECRET);

        MvcResult result = mockMvc.perform(signedPost(PARTNER_PATH, signed))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn();

        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION_ID);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("path").asText()).isEqualTo(PARTNER_PATH);
        assertThat(response.path("partnerCode").asText()).isEqualTo("XBANK");
        assertThat(response.path("keyId").asText()).isEqualTo(ACTIVE_KEY_ID);
        assertThat(response.path("principalType").asText()).isEqualTo("PartnerPrincipal");
        assertThat(response.path("authorities").get(0).asText()).isEqualTo("ROLE_PARTNER");
        assertThat(response.path("envelopeMessageId").asText()).isEqualTo(MESSAGE_ID);
        assertThat(response.path("envelopeCorrelationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(response.path("envelopeMessageType").asText()).isEqualTo("CLAIM.SURVEY.RESULT");
        assertThat(response.path("mdcCorrelationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(response.path("claimNumber").asText()).isEqualTo("CLM-2026-000123");
        assertThat(response.path("surveyStatus").asText()).isEqualTo("COMPLETED");
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        assertThat(response.toString()).doesNotContain(ACTIVE_SECRET);
    }

    @Test
    void internalIntegrationEndpointUsesTheSamePartnerTrustPipeline() throws Exception {
        byte[] body = validBody();
        Signed signed = sign(body, ACTIVE_KEY_ID, ACTIVE_SECRET);

        MvcResult result = mockMvc.perform(signedPost(INTERNAL_PATH, signed)
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn();

        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("path").asText()).isEqualTo(INTERNAL_PATH);
        assertThat(response.path("partnerCode").asText()).isEqualTo("XBANK");
        assertThat(response.path("mdcCorrelationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION_ID);
    }

    @Test
    void acceptsASignatureMadeWithTheNextRotationKeyDuringKeyRotation() throws Exception {
        byte[] body = validBody();
        Signed signed = sign(body, NEXT_KEY_ID, NEXT_SECRET);

        MvcResult result = mockMvc.perform(signedPost(PARTNER_PATH, signed))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn();

        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("partnerCode").asText()).isEqualTo("XBANK");
        assertThat(response.path("keyId").asText()).isEqualTo(NEXT_KEY_ID);
    }

    @Test
    void rejectsMissingUnknownAndWhitespaceKeyIdsAsUnknownPartner() throws Exception {
        byte[] body = validBody();
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String signature = signer.sign(ACTIVE_SECRET, timestamp, body);

        for (String keyId : new String[]{null, "", "   ", "unknown-key-id"}) {
            MvcResult result = mockMvc.perform(
                            postWithHeaders(PARTNER_PATH, body, keyId, timestamp, signature))
                    .andReturn();
            assertErrorContract(result, 401, "UNKNOWN_PARTNER");
        }
    }

    @Test
    void rejectsMissingMalformedAndTamperedSignatures() throws Exception {
        byte[] body = validBody();
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String validSignature = signer.sign(ACTIVE_SECRET, timestamp, body);

        MvcResult missingSignature = mockMvc.perform(
                postWithHeaders(PARTNER_PATH, body, ACTIVE_KEY_ID, timestamp, null)).andReturn();
        assertErrorContract(missingSignature, 401, "SIGNATURE_INVALID");

        MvcResult missingTimestamp = mockMvc.perform(
                postWithHeaders(PARTNER_PATH, body, ACTIVE_KEY_ID, null, validSignature)).andReturn();
        assertErrorContract(missingTimestamp, 401, "SIGNATURE_INVALID");

        MvcResult malformed = mockMvc.perform(
                postWithHeaders(PARTNER_PATH, body, ACTIVE_KEY_ID, timestamp, "v1=deadbeef")).andReturn();
        assertErrorContract(malformed, 401, "SIGNATURE_INVALID");

        byte[] tamperedBody = new String(body, StandardCharsets.UTF_8)
                .replace("\"COMPLETED\"", "\"PENDING_X\"").getBytes(StandardCharsets.UTF_8);
        MvcResult tampered = mockMvc.perform(
                postWithHeaders(PARTNER_PATH, tamperedBody, ACTIVE_KEY_ID, timestamp, validSignature)).andReturn();
        assertErrorContract(tampered, 401, "SIGNATURE_INVALID");

        // The failed attempts above must not consume the valid signature's replay slot.
        MvcResult accepted = mockMvc.perform(signedPost(PARTNER_PATH,
                        new Signed(body, ACTIVE_KEY_ID, timestamp, validSignature)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn();
        assertThat(accepted.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void rejectsStaleFutureAndMalformedTimestampsAfterSignatureVerification() throws Exception {
        byte[] body = validBody();

        for (Instant timestampInstant : new Instant[]{
                clock.instant().minusSeconds(301),
                clock.instant().plusSeconds(301)}) {
            String timestamp = PartnerHmacSigner.formatTimestamp(timestampInstant);
            String signature = signer.sign(ACTIVE_SECRET, timestamp, body);
            MvcResult result = mockMvc.perform(postWithHeaders(
                    PARTNER_PATH, body, ACTIVE_KEY_ID, timestamp, signature)).andReturn();
            assertErrorContract(result, 401, "TIMESTAMP_SKEW");
        }

        String malformedTimestamp = "2026-12-30T10:00:00+00:00";
        String malformedSignature = signer.sign(ACTIVE_SECRET, malformedTimestamp, body);
        MvcResult malformed = mockMvc.perform(postWithHeaders(
                PARTNER_PATH, body, ACTIVE_KEY_ID, malformedTimestamp, malformedSignature)).andReturn();
        assertErrorContract(malformed, 401, "TIMESTAMP_SKEW");
    }

    @Test
    void rejectsAnExactReplayOfAnAlreadyAcceptedRequest() throws Exception {
        byte[] body = validBody();
        Signed signed = sign(body, ACTIVE_KEY_ID, ACTIVE_SECRET);

        mockMvc.perform(signedPost(PARTNER_PATH, signed))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());

        MvcResult replay = mockMvc.perform(signedPost(PARTNER_PATH, signed)).andReturn();
        assertErrorContract(replay, 401, "REPLAY_DETECTED");
    }

    @Test
    void rejectsStructurallyInvalidEnvelopesOnlyAfterTrustVerificationPasses() throws Exception {
        ObjectNode missingMessageId = validNode();
        ((ObjectNode) missingMessageId.path("header")).remove("messageId");
        byte[] missingMessageIdBytes = objectMapper.writeValueAsBytes(missingMessageId);
        Signed missingMessageIdSigned = sign(missingMessageIdBytes, ACTIVE_KEY_ID, ACTIVE_SECRET);

        MvcResult structureFailure = mockMvc.perform(
                signedPost(PARTNER_PATH, missingMessageIdSigned)).andReturn();
        JsonNode body = assertErrorContract(structureFailure, 400, "INVALID_ENVELOPE");
        assertThat(body.path("error").path("correlationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(body.path("error").path("details").toString()).contains("messageId");

        byte[] malformedJson = "{".getBytes(StandardCharsets.UTF_8);
        Signed malformedSigned = sign(malformedJson, ACTIVE_KEY_ID, ACTIVE_SECRET);
        MvcResult parseFailure = mockMvc.perform(signedPost(PARTNER_PATH, malformedSigned)).andReturn();
        JsonNode parseBody = assertErrorContract(parseFailure, 400, "INVALID_ENVELOPE");
        assertThat(parseBody.path("error").path("correlationId").asText()).matches(UUID_PATTERN);
    }

    @Test
    void rejectsIdentityAssertionsThatDoNotMatchTheAuthenticatedPartner() throws Exception {
        ObjectNode wrongCompany = validNode();
        ((ObjectNode) wrongCompany.path("request").path("metadata")).put("company", "OTHER_BANK");
        byte[] wrongCompanyBytes = objectMapper.writeValueAsBytes(wrongCompany);
        MvcResult companyResult = mockMvc.perform(signedPost(
                PARTNER_PATH, sign(wrongCompanyBytes, ACTIVE_KEY_ID, ACTIVE_SECRET))).andReturn();
        JsonNode companyBody = assertErrorContract(companyResult, 403, "IDENTITY_MISMATCH");
        assertThat(companyBody.path("error").path("correlationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(companyBody.path("error").path("details").toString())
                .contains("request.metadata.company");

        // Actor constraints are pinned by the envelope schema for this message
        // type, so structure validation rejects them before the identity layer
        // (defense in depth: PartnerIdentityVerifier is unit-tested directly).
        ObjectNode wrongActor = validNode();
        ((ObjectNode) wrongActor.path("request").path("metadata").path("actor"))
                .put("id", "OTHER_BANK:CALLBACK");
        byte[] wrongActorBytes = objectMapper.writeValueAsBytes(wrongActor);
        MvcResult actorResult = mockMvc.perform(signedPost(
                PARTNER_PATH, sign(wrongActorBytes, ACTIVE_KEY_ID, ACTIVE_SECRET))).andReturn();
        JsonNode actorBody = assertErrorContract(actorResult, 400, "INVALID_ENVELOPE");
        assertThat(actorBody.path("error").path("correlationId").asText()).isEqualTo(CORRELATION_ID);
        assertThat(actorBody.path("error").path("details").toString())
                .contains("request.metadata.actor.id");
    }

    @Test
    void partnerChainDoesNotReplaceTheExistingJwtChainOnApplicationEndpoints() throws Exception {
        String correlationId = "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d".toUpperCase();
        MvcResult result = mockMvc.perform(get("/api/plans")
                        .header(CorrelationIdFilter.HEADER, correlationId))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER))
                .isEqualTo(CORRELATION_ID);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("statusCode").asInt()).isEqualTo(401);
        assertThat(body.path("errorType").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.path("path").asText()).isEqualTo("/api/plans");
        assertThat(body.path("error").isMissingNode()).isTrue();

        // A JWT header does not authenticate a partner endpoint; the partner chain has its own matcher.
        byte[] partnerBody = validBody();
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String signature = signer.sign(ACTIVE_SECRET, timestamp, partnerBody);
        MvcResult withJwt = mockMvc.perform(postWithHeaders(
                        PARTNER_PATH, partnerBody, null, timestamp, signature)
                        .header("Authorization", "Bearer not-a-partner-credential"))
                .andReturn();
        assertErrorContract(withJwt, 401, "UNKNOWN_PARTNER");
    }

    private JsonNode assertErrorContract(MvcResult result, int status, String code) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("success").isBoolean()).isTrue();
        assertThat(body.path("success").asBoolean()).isFalse();
        JsonNode error = body.path("error");
        assertThat(error.path("code").asText()).isEqualTo(code);
        assertThat(error.path("message").asText()).isNotBlank();
        assertThat(error.path("retryable").isBoolean()).isTrue();
        assertThat(error.path("retryable").asBoolean()).isFalse();
        assertThat(error.path("details").isArray()).isTrue();
        assertThat(error.path("details").size()).isGreaterThan(0);
        String correlationId = error.path("correlationId").asText();
        assertThat(correlationId).matches(UUID_PATTERN);
        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER)).isEqualTo(correlationId);
        assertThat(body.path("timestamp").asText()).matches(TIMESTAMP_PATTERN);
        return body;
    }

    private byte[] validBody() throws Exception {
        return Files.readString(IntegrationFixtures.contractsRoot()
                .resolve("fixtures/valid/claim-survey-result.valid.json"))
                .getBytes(StandardCharsets.UTF_8);
    }

    private ObjectNode validNode() throws Exception {
        return IntegrationFixtures.validResult(objectMapper);
    }

    private Signed sign(byte[] body, String keyId, String secret) {
        long offset = SEQUENCE.incrementAndGet();
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant().plusMillis(offset));
        String signature = signer.sign(secret, timestamp, body);
        return new Signed(body, keyId, timestamp, signature);
    }

    private MockHttpServletRequestBuilder signedPost(String path, Signed signed) {
        return postWithHeaders(path, signed.body(), signed.keyId(), signed.timestamp(), signed.signature());
    }

    private MockHttpServletRequestBuilder postWithHeaders(String path, byte[] body,
                                                          String keyId, String timestamp,
                                                          String signature) {
        MockHttpServletRequestBuilder builder = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (keyId != null) {
            builder.header(PartnerRequestVerifier.HEADER_KEY_ID, keyId);
        }
        if (timestamp != null) {
            builder.header(PartnerRequestVerifier.HEADER_TIMESTAMP, timestamp);
        }
        if (signature != null) {
            builder.header(PartnerRequestVerifier.HEADER_SIGNATURE, signature);
        }
        return builder;
    }

    private record Signed(byte[] body, String keyId, String timestamp, String signature) {
    }
}
