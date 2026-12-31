package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKey;
import com.insurance.insurancemgmt.integration.persistence.IdempotencyKeyRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationMessageRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequest;
import com.insurance.insurancemgmt.integration.persistence.IntegrationRequestRepository;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatus;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistory;
import com.insurance.insurancemgmt.integration.persistence.IntegrationStatusHistoryRepository;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import com.insurance.insurancemgmt.integration.support.IntegrationFixtures;
import com.insurance.insurancemgmt.integration.web.CorrelationIdFilter;
import com.insurance.insurancemgmt.user.User;
import com.insurance.insurancemgmt.user.UserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Full-application M5 submit tests: real JWT security chain, integration
 * configuration, persistence, state machine, idempotency and outbound X Bank
 * client against WireMock.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SubmitClaimSurveyIntegrationTest {

    private static final String SECRET = "active-secret-for-test";
    private static final String KEY_ID = "xbank-2026-01";
    private static final String PARTNER_PATH = "/api/integration/claim-surveys";
    private static WireMockServer wireMock;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        WireMockServer server = wireMock();
        registry.add("app.integration.enabled", () -> "true");
        registry.add("spring.datasource.url", () ->
                "jdbc:h2:mem:submit_integration_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE");
        // The whole partner list must live in this single (highest-precedence)
        // property source: Spring Boot replaces lists, it does not merge them.
        registry.add("app.integration.partners[0].code", () -> "XBANK");
        registry.add("app.integration.partners[0].name", () -> "X Bank (motor survey partner)");
        registry.add("app.integration.partners[0].enabled", () -> "true");
        registry.add("app.integration.partners[0].base-url", server::baseUrl);
        registry.add("app.integration.partners[0].connect-timeout-ms", () -> "2000");
        registry.add("app.integration.partners[0].read-timeout-ms", () -> "5000");
        registry.add("app.integration.partners[0].callback-timeout-seconds", () -> "1800");
        registry.add("app.integration.partners[0].schema-version", () -> "1.0");
        registry.add("app.integration.partners[0].auth-type", () -> "HMAC_SHA256");
        registry.add("app.integration.partners[0].active-key-id", () -> KEY_ID);
        registry.add("app.integration.partners[0].active-key-secret", () -> SECRET);
        registry.add("app.integration.resilience.initial-backoff-ms", () -> "1");
        registry.add("app.integration.resilience.max-backoff-ms", () -> "5");
        registry.add("app.integration.resilience.retry-jitter-ms", () -> "0");
    }

    private static synchronized WireMockServer wireMock() {
        if (wireMock == null) {
            wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
            wireMock.start();
        }
        return wireMock;
    }

    @AfterAll
    static void stopWireMock() {
        if (wireMock != null) {
            wireMock.stop();
            wireMock = null;
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private IntegrationRequestRepository requestRepository;
    @Autowired private IntegrationStatusHistoryRepository historyRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private IntegrationMessageRepository messageRepository;
    @Autowired private PartnerResilienceRegistry resilienceRegistry;
    @Autowired private PartnerHmacSigner signer;
    @Autowired private UserRepository userRepository;

    @BeforeEach
    void resetState() {
        wireMock.resetAll();
        resilienceRegistry.clear();
        historyRepository.deleteAll();
        messageRepository.deleteAll();
        idempotencyKeyRepository.deleteAll();
        requestRepository.deleteAll();
    }

    @Test
    void successfulSubmitSignsRequestPersistsStateAndReturns202() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-7781\"}")));
        String token = adminToken();
        long actorId = adminUserId();
        UUID correlationId = UUID.randomUUID();
        String key = idempotencyKey();
        ObjectNode envelope = envelope(UUID.randomUUID(), correlationId, key, actorId);

        MvcResult result = submit(token, envelope);

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER))
                .isEqualTo(correlationId.toString());
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("success").asBoolean()).isTrue();
        assertThat(body.path("data").path("correlationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(body.path("data").path("status").asText()).isEqualTo("AWAITING_CALLBACK");
        assertThat(body.path("data").path("partnerReference").asText()).isEqualTo("XB-SURV-7781");

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        var partnerRequest = wireMock.getAllServeEvents().get(0).getRequest();
        assertThat(partnerRequest.getMethod().getName()).isEqualTo("POST");
        assertThat(partnerRequest.getHeader("X-Partner-Key-Id")).isEqualTo(KEY_ID);
        assertThat(partnerRequest.getHeader("X-Correlation-Id"))
                .isEqualTo(correlationId.toString());
        String timestamp = partnerRequest.getHeader("X-Partner-Timestamp");
        assertThat(timestamp).isNotBlank();
        assertThat(partnerRequest.getHeader("X-Partner-Signature"))
                .isEqualTo(signer.sign(SECRET, timestamp, partnerRequest.getBody()));
        JsonNode sentEnvelope = objectMapper.readTree(partnerRequest.getBody());
        assertThat(sentEnvelope.path("header").path("messageId").asText())
                .isEqualTo(envelope.path("header").path("messageId").asText());
        assertThat(sentEnvelope.path("header").path("idempotencyKey").asText()).isEqualTo(key);

        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.AWAITING_CALLBACK);
        assertThat(saved.getPartnerReference()).isEqualTo("XB-SURV-7781");
        assertThat(saved.getPartnerCode()).isEqualTo("XBANK");
        assertThat(saved.getCompletedAt()).isNull();
        assertThat(saved.getFailureCode()).isNull();
        assertThat(saved.getVersion()).isNotNull();

        List<IntegrationStatusHistory> history = historyRepository
                .findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId);
        assertThat(history).extracting(IntegrationStatusHistory::getNewStatus)
                .containsExactly(IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK);
        assertThat(history.get(0).getPreviousStatus()).isNull();

        IdempotencyKey idempotency = idempotencyKeyRepository
                .findByPartnerCodeAndIdempotencyKey("XBANK", key).orElseThrow();
        assertThat(idempotency.getRequestId()).isEqualTo(saved.getId());
        assertThat(idempotency.getResponseStatus()).isEqualTo(202);
        assertThat(idempotency.getResponseSnapshot().path("correlationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(idempotency.getResponseSnapshot().path("partnerReference").asText())
                .isEqualTo("XB-SURV-7781");
        assertThat(Duration.between(idempotency.getCreatedAt(), idempotency.getExpiresAt())
                .toDays()).isGreaterThanOrEqualTo(29);
    }

    @Test
    void retriesTransientPartnerFailuresAndSucceedsOnThirdAttempt() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys")).inScenario("submit-retry")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("second"));
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys")).inScenario("submit-retry")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("third"));
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys")).inScenario("submit-retry")
                .whenScenarioStateIs("third")
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-RETRY\"}")));
        String token = adminToken();
        ObjectNode envelope = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());

        MvcResult result = submit(token, envelope);

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("data").path("partnerReference").asText())
                .isEqualTo("XB-SURV-RETRY");
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(wireMock.getAllServeEvents()).hasSize(3);
        String expectedBody = new String(objectMapper.writeValueAsBytes(envelope),
                StandardCharsets.UTF_8);
        assertThat(wireMock.getAllServeEvents()).allSatisfy(event ->
                assertThat(event.getRequest().getBodyAsString()).isEqualTo(expectedBody));
        IntegrationRequest saved = requestRepository
                .findByCorrelationId(UUID.fromString(envelope.path("header")
                        .path("correlationId").asText())).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.AWAITING_CALLBACK);
    }

    @Test
    void exhaustedServerErrorsMarkRequestFailedAndReplayStoredFailure() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(503)));
        String token = adminToken();
        UUID correlationId = UUID.randomUUID();
        String key = idempotencyKey();
        ObjectNode envelope = envelope(UUID.randomUUID(), correlationId, key, adminUserId());

        MvcResult result = submit(token, envelope);

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(result.getResponse().getHeader(CorrelationIdFilter.HEADER))
                .isEqualTo(correlationId.toString());
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("success").asBoolean()).isFalse();
        assertThat(body.path("error").path("code").asText()).isEqualTo("PARTNER_UNAVAILABLE");
        assertThat(body.path("error").path("retryable").asBoolean()).isTrue();
        assertThat(body.path("error").path("correlationId").asText())
                .isEqualTo(correlationId.toString());

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.FAILED);
        assertThat(saved.getFailureCode()).isEqualTo("PARTNER_UNAVAILABLE");
        assertThat(saved.getFailureMessage()).contains("503");
        assertThat(saved.getCompletedAt()).isNotNull();
        assertThat(historyRepository.findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId))
                .extracting(IntegrationStatusHistory::getNewStatus)
                .containsExactly(IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.FAILED);
        IdempotencyKey idempotency = idempotencyKeyRepository
                .findByPartnerCodeAndIdempotencyKey("XBANK", key).orElseThrow();
        assertThat(idempotency.getResponseStatus()).isEqualTo(503);
        assertThat(idempotency.getResponseSnapshot().path("errorCode").asText())
                .isEqualTo("PARTNER_UNAVAILABLE");

        // Same key + same payload replays the stored failure without calling the partner again.
        MvcResult replay = submit(token, envelope);
        assertThat(replay.getResponse().getStatus()).isEqualTo(503);
        JsonNode replayBody = objectMapper.readTree(replay.getResponse().getContentAsByteArray());
        assertThat(replayBody.path("error").path("code").asText()).isEqualTo("PARTNER_UNAVAILABLE");
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isEqualTo(1);
    }

    @Test
    void clientErrorIsNotRetriedAndMapsToStableErrorCode() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(400)));
        String token = adminToken();
        UUID correlationId = UUID.randomUUID();
        ObjectNode envelope = envelope(UUID.randomUUID(), correlationId,
                idempotencyKey(), adminUserId());

        MvcResult result = submit(token, envelope);

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("PAYLOAD_INVALID");
        assertThat(body.path("error").path("retryable").asBoolean()).isFalse();
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        IntegrationRequest saved = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.FAILED);
        assertThat(saved.getFailureCode()).isEqualTo("PAYLOAD_INVALID");
    }

    @Test
    void partner409MapsToDuplicateRequestWithoutRetry() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(409)));
        String token = adminToken();
        ObjectNode envelope = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());

        MvcResult result = submit(token, envelope);

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("DUPLICATE_REQUEST");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
    }

    @Test
    void duplicateSameKeyAndPayloadReplaysStoredResponseWithoutCallingPartnerAgain()
            throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-7781\"}")));
        String token = adminToken();
        UUID correlationId = UUID.randomUUID();
        String key = idempotencyKey();
        ObjectNode first = envelope(UUID.randomUUID(), correlationId, key, adminUserId());

        MvcResult firstResult = submit(token, first);
        assertThat(firstResult.getResponse().getStatus()).isEqualTo(202);

        ObjectNode retry = envelope(UUID.randomUUID(), UUID.randomUUID(), key, adminUserId());
        MvcResult retryResult = submit(token, retry);

        assertThat(retryResult.getResponse().getStatus()).isEqualTo(202);
        JsonNode retryBody = objectMapper.readTree(retryResult.getResponse().getContentAsByteArray());
        assertThat(retryBody.path("data").path("correlationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(retryBody.path("data").path("partnerReference").asText())
                .isEqualTo("XB-SURV-7781");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isEqualTo(1);
    }

    @Test
    void duplicateKeyWithDifferentPayloadReturns409DuplicateRequest() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-7781\"}")));
        String token = adminToken();
        String key = idempotencyKey();
        ObjectNode first = envelope(UUID.randomUUID(), UUID.randomUUID(), key, adminUserId());
        assertThat(submit(token, first).getResponse().getStatus()).isEqualTo(202);

        ObjectNode changed = envelope(UUID.randomUUID(), UUID.randomUUID(), key, adminUserId());
        ((ObjectNode) changed.path("request").path("payload").path("claimAmount"))
                .put("amount", "99000.00");
        MvcResult conflict = submit(token, changed);

        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = objectMapper.readTree(conflict.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("DUPLICATE_REQUEST");
        assertThat(body.path("error").path("details").toString())
                .contains("header.idempotencyKey");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isEqualTo(1);
    }

    @Test
    void invalidEnvelopeIsRejectedBeforePersistenceOrPartnerCall() throws Exception {
        String token = adminToken();
        ObjectNode invalid = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());
        ((ObjectNode) invalid.path("header")).remove("messageId");

        MvcResult result = submit(token, invalid);

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("INVALID_ENVELOPE");
        assertThat(body.path("error").path("details").toString()).contains("messageId");
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isZero();
    }

    @Test
    void identityMismatchesAreRejectedBeforePersistenceOrPartnerCall() throws Exception {
        String token = adminToken();
        ObjectNode wrongCompany = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());
        ((ObjectNode) wrongCompany.path("request").path("metadata"))
                .put("company", "OTHER_BANK");
        MvcResult companyResult = submit(token, wrongCompany);
        assertThat(companyResult.getResponse().getStatus()).isEqualTo(403);
        JsonNode companyBody = objectMapper.readTree(companyResult.getResponse().getContentAsByteArray());
        assertThat(companyBody.path("error").path("code").asText())
                .isEqualTo("IDENTITY_MISMATCH");
        assertThat(companyBody.path("error").path("details").toString())
                .contains("request.metadata.company");

        ObjectNode wrongActor = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId() + 9999);
        MvcResult actorResult = submit(token, wrongActor);
        assertThat(actorResult.getResponse().getStatus()).isEqualTo(403);
        JsonNode actorBody = objectMapper.readTree(actorResult.getResponse().getContentAsByteArray());
        assertThat(actorBody.path("error").path("code").asText()).isEqualTo("IDENTITY_MISMATCH");
        assertThat(actorBody.path("error").path("details").toString())
                .contains("request.metadata.actor");

        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isZero();
    }

    @Test
    void unknownTargetPartnerIsRejectedAsUnknownPartner() throws Exception {
        String token = adminToken();
        ObjectNode unknown = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());
        ((ObjectNode) unknown.path("header")).put("target", "OTHERBANK");
        ((ObjectNode) unknown.path("request").path("metadata")).put("company", "OTHERBANK");

        MvcResult result = submit(token, unknown);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("error").path("code").asText()).isEqualTo("UNKNOWN_PARTNER");
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.count()).isZero();
    }

    @Test
    void unauthenticatedSubmitUsesExistingJwtEntryPoint() throws Exception {
        ObjectNode envelope = envelope(UUID.randomUUID(), UUID.randomUUID(),
                idempotencyKey(), adminUserId());

        MvcResult result = mockMvc.perform(post(PARTNER_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(envelope)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("errorType").asText()).isEqualTo("UNAUTHORIZED");
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/claim-surveys")));
    }

    private ObjectNode envelope(UUID messageId, UUID correlationId, String idempotencyKey,
                                long actorId) throws Exception {
        ObjectNode node = IntegrationFixtures.validRequest(objectMapper);
        ObjectNode header = (ObjectNode) node.path("header");
        header.put("messageId", messageId.toString());
        header.put("correlationId", correlationId.toString());
        header.put("idempotencyKey", idempotencyKey);
        ObjectNode actor = (ObjectNode) node.path("request").path("metadata").path("actor");
        actor.put("type", "USER");
        actor.put("id", Long.toString(actorId));
        actor.put("role", "ADMIN");
        return node;
    }

    private MvcResult submit(String token, ObjectNode envelope) throws Exception {
        String correlationId = envelope.path("header").path("correlationId").asText();
        return mockMvc.perform(post(PARTNER_PATH)
                        .header("Authorization", "Bearer " + token)
                        .header(CorrelationIdFilter.HEADER, correlationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(envelope)))
                .andReturn();
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(
                                Map.of("email", "admin@insurance.com", "password", "Admin@123"))))
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        return body.path("data").path("token").asText();
    }

    private long adminUserId() {
        User admin = userRepository.findByEmail("admin@insurance.com").orElseThrow();
        return admin.getId();
    }

    private static String idempotencyKey() {
        return "survey-req:" + UUID.randomUUID();
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder jsonResponse(
            int status, String body) {
        return aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(body);
    }
}
