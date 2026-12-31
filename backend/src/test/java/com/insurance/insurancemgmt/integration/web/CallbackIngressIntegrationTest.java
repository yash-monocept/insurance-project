package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKeyRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestService;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistory;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistoryRepository;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * M7 callback ingress integration tests through the real partner security
 * chain and H2 persistence.
 */
@SpringBootTest(properties = {
        "app.integration.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:callback_integration_test;MODE=PostgreSQL;"
                + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE",
        "XBANK_NEXT_KEY_ID=xbank-2026-02",
        "XBANK_ACTIVE_KEY_SECRET=active-secret-for-test",
        "XBANK_NEXT_KEY_SECRET=next-secret-for-test"
})
@AutoConfigureMockMvc
class CallbackIngressIntegrationTest {

    private static final String SECRET = "active-secret-for-test";
    private static final String KEY_ID = "xbank-2026-01";
    private static final String LAMBDA_KEY_ID = "lambda-test-key";
    private static final String LAMBDA_SECRET = "lambda-test-secret";
    private static final String CALLBACK_PATH = "/internal/integration/callbacks";
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PartnerHmacSigner signer;
    @Autowired private Clock clock;
    @Autowired private IntegrationRequestRepository requestRepository;
    @Autowired private IntegrationStatusHistoryRepository historyRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private IntegrationMessageRepository messageRepository;
    @Autowired private IntegrationRequestService requestService;

    @AfterEach
    void resetState() {
        historyRepository.deleteAll();
        messageRepository.deleteAll();
        idempotencyKeyRepository.deleteAll();
        requestRepository.deleteAll();
    }

    @Test
    void completedCallbackTransitionsThroughFullStateMachine() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        // Pre-create an integration request in AWAITING_CALLBACK state
        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000123", "XB-SURV-7781");

        ObjectNode callback = callbackNode(
                UUID.fromString("2c3d4e5f-6071-4b82-9c93-a4b5c6d7e8f9"),
                correlationId, requestMessageId,
                "xbank:survey-result:XB-SURV-7781",
                "CLM-2026-000123", "XB-SURV-7781", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body))
                        .header("X-Correlation-Id", correlationId.toString()))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("data").path("correlationId").asText()).isEqualTo(correlationId.toString());
        assertThat(response.path("data").path("status").asText()).isEqualTo("COMPLETED");

        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.COMPLETED);
        assertThat(saved.getPartnerReference()).isEqualTo("XB-SURV-7781");
        assertThat(saved.getCompletedAt()).isNotNull();

        List<IntegrationStatusHistory> history = historyRepository
                .findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId);
        assertThat(history).extracting(IntegrationStatusHistory::getNewStatus)
                .containsExactly(
                        IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK,
                        IntegrationStatus.CALLBACK_RECEIVED, IntegrationStatus.APPLIED,
                        IntegrationStatus.COMPLETED);
    }

    @Test
    void failedCallbackTransitionsToFailed() throws Exception {
        UUID correlationId = UUID.fromString("7a2e3d4c-5b60-4f8c-9d1e-2f3a4b5c6d7e");
        UUID requestMessageId = UUID.fromString("4e5f6071-8293-4da4-be15-c6d7e8f90123");

        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000124", "XB-SURV-7782");

        ObjectNode callback = callbackNode(
                UUID.fromString("3d4e5f60-7182-4c93-ad04-b5c6d7e8f901"),
                correlationId, requestMessageId,
                "xbank:survey-result:XB-SURV-7782",
                "CLM-2026-000124", "XB-SURV-7782", "FAILED");

        ObjectNode payload = (ObjectNode) callback.path("request").path("payload");
        payload.put("failureReason", "Vehicle could not be located for inspection.");
        payload.remove("assessment");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.FAILED);
        assertThat(saved.getFailureCode()).isEqualTo("SURVEY_FAILED");
        assertThat(saved.getFailureMessage()).contains("Vehicle could not be located");
    }

    @Test
    void duplicateCallbackSameMessageIdReturns200WithoutReapplying() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000123", "XB-SURV-7781");

        ObjectNode callback = callbackNode(
                UUID.fromString("2c3d4e5f-6071-4b82-9c93-a4b5c6d7e8f9"),
                correlationId, requestMessageId,
                "xbank:survey-result:XB-SURV-7781",
                "CLM-2026-000123", "XB-SURV-7781", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        // First callback
        MvcResult first = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();
        assertThat(first.getResponse().getStatus()).isEqualTo(200);

        // Same messageId redelivered - returns 200 without reapplying
        Signed signedAgain = sign(body);
        MvcResult duplicate = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signedAgain.timestamp())
                        .header("X-Partner-Signature", signedAgain.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signedAgain.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signedAgain.timestamp(), body)))
                .andReturn();

        assertThat(duplicate.getResponse().getStatus()).isEqualTo(200);
        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.COMPLETED);
        assertThat(requestRepository.count()).isEqualTo(1);
    }

    @Test
    void unknownCorrelationIdReturnsPayloadInvalid() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000123", "XB-SURV-7781");

        // Use a different correlationId in the callback -> orphan/unknown
        ObjectNode callback = callbackNode(
                UUID.randomUUID(), UUID.randomUUID(), requestMessageId,
                "xbank:survey-result:unknown",
                "CLM-2026-000123", "XB-SURV-7781", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("error").path("code").asText()).isEqualTo("PAYLOAD_INVALID");
    }

    @Test
    void wrongCausationIdReturnsPayloadInvalid() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000123", "XB-SURV-7781");

        ObjectNode callback = callbackNode(
                UUID.randomUUID(), correlationId, UUID.randomUUID(), // wrong causationId
                "xbank:survey-result:XB-SURV-7781",
                "CLM-2026-000123", "XB-SURV-7781", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("error").path("code").asText()).isEqualTo("PAYLOAD_INVALID");
        assertThat(response.path("error").path("details").toString()).contains("causationId");
    }

    @Test
    void wrongPartnerReferenceReturnsIdentityMismatch() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        createAwaitingRequest(correlationId, requestMessageId, "XBANK",
                "CLM-2026-000123", "XB-SURV-7781");

        ObjectNode callback = callbackNode(
                UUID.randomUUID(), correlationId, requestMessageId,
                "xbank:survey-result:XB-SURV-7781",
                "CLM-2026-000123", "OTHER-REF-9999", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("error").path("code").asText()).isEqualTo("IDENTITY_MISMATCH");
    }

    @Test
    void callbackNotInAwaitingStateReturnsPayloadInvalid() throws Exception {
        UUID correlationId = UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");
        UUID requestMessageId = UUID.fromString("1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8");

        // Create request in SUBMITTED state (not yet AWAITING_CALLBACK)
        createSubmittedRequest(correlationId, requestMessageId, "XBANK", "CLM-2026-000123");

        ObjectNode callback = callbackNode(
                UUID.randomUUID(), correlationId, requestMessageId,
                "xbank:survey-result:XB-SURV-7781",
                "CLM-2026-000123", "XB-SURV-7781", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);
        Signed signed = sign(body);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Partner-Key-Id", KEY_ID)
                        .header("X-Partner-Timestamp", signed.timestamp())
                        .header("X-Partner-Signature", signed.signature())
                        .header("X-Lambda-Key-Id", LAMBDA_KEY_ID)
                        .header("X-Lambda-Timestamp", signed.timestamp())
                        .header("X-Lambda-Signature",
                                signer.sign(LAMBDA_SECRET, signed.timestamp(), body)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("error").path("code").asText()).isEqualTo("PAYLOAD_INVALID");
    }

    @Test
    void unauthenticatedCallbackReturns401() throws Exception {
        ObjectNode callback = callbackNode(
                UUID.randomUUID(), UUID.randomUUID(), null,
                "xbank:survey-result:unknown",
                "CLM-9999-99999", "XB-UNKNOWN", "COMPLETED");

        byte[] body = objectMapper.writeValueAsBytes(callback);

        MvcResult result = mockMvc.perform(post(CALLBACK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
    }

    // ---------- helpers ----------

    private void createAwaitingRequest(UUID correlationId, UUID requestMessageId,
                                       String partnerCode, String claimNumber,
                                       String partnerReference) {
        IntegrationRequest request = requestService.createRequest(
                correlationId, requestMessageId, partnerCode,
                "CLAIM.SURVEY.REQUEST", "1.0",
                "survey-req:" + claimNumber + ":1",
                objectMapper.createObjectNode().put("claimNumber", claimNumber));
        requestService.transition(correlationId, IntegrationStatus.RECEIVED,
                IntegrationStatus.VALIDATED, "validated");
        requestService.transition(correlationId, IntegrationStatus.VALIDATED,
                IntegrationStatus.SUBMITTED, "submitted");
        requestService.transitionWithPartnerReference(
                correlationId, IntegrationStatus.SUBMITTED,
                IntegrationStatus.AWAITING_CALLBACK, partnerReference, "awaiting");
    }

    private void createSubmittedRequest(UUID correlationId, UUID requestMessageId,
                                        String partnerCode, String claimNumber) {
        IntegrationRequest request = requestService.createRequest(
                correlationId, requestMessageId, partnerCode,
                "CLAIM.SURVEY.REQUEST", "1.0",
                "survey-req:" + claimNumber + ":1",
                objectMapper.createObjectNode().put("claimNumber", claimNumber));
        requestService.transition(correlationId, IntegrationStatus.RECEIVED,
                IntegrationStatus.VALIDATED, "validated");
        requestService.transition(correlationId, IntegrationStatus.VALIDATED,
                IntegrationStatus.SUBMITTED, "submitted");
    }

    private ObjectNode callbackNode(UUID messageId, UUID correlationId, UUID causationId,
                                    String idempotencyKey, String claimNumber,
                                    String partnerReference, String surveyStatus) throws Exception {
        ObjectNode node = IntegrationFixtures.validResult(objectMapper);
        ObjectNode header = (ObjectNode) node.path("header");
        header.put("messageId", messageId.toString());
        header.put("correlationId", correlationId.toString());
        if (causationId != null) {
            header.put("causationId", causationId.toString());
        } else {
            header.remove("causationId");
        }
        header.put("idempotencyKey", idempotencyKey);
        ObjectNode payload = (ObjectNode) node.path("request").path("payload");
        payload.put("claimNumber", claimNumber);
        payload.put("partnerReference", partnerReference);
        payload.put("surveyStatus", surveyStatus);
        if ("COMPLETED".equals(surveyStatus)) {
            payload.put("surveyedAt", "2026-12-30T10:55:00Z");
            ObjectNode surveyor = objectMapper.createObjectNode();
            surveyor.put("name", "R. Menon");
            surveyor.put("registrationNumber", "SURV-KA-2211");
            payload.set("surveyor", surveyor);
            ObjectNode assessment = objectMapper.createObjectNode();
            assessment.put("repairable", true);
            assessment.put("totalLoss", false);
            ObjectNode cost = objectMapper.createObjectNode();
            cost.put("amount", "62000.00");
            cost.put("currency", "INR");
            assessment.set("estimatedRepairCost", cost);
            assessment.put("recommendation", "PARTIAL");
            payload.set("assessment", assessment);
        }
        return node;
    }

    /**
     * Signs the body and returns the timestamp used for signing, so callers
     * can use the same timestamp in the request header.
     */
    private Signed sign(byte[] body) {
        long offset = SEQUENCE.incrementAndGet();
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant().plusMillis(offset));
        String signature = signer.sign(SECRET, timestamp, body);
        return new Signed(timestamp, signature);
    }

    private record Signed(String timestamp, String signature) {
    }
}
