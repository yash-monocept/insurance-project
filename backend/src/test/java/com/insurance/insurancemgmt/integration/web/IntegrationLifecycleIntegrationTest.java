package com.insurance.insurancemgmt.integration.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.metrics.IntegrationMetrics;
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
import com.insurance.insurancemgmt.support.IntegrationTestSupport;
import com.insurance.insurancemgmt.user.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Full-application M9/M11 lifecycle proof: admin DLQ listing, retry/replay
 * through the real submit pipeline and X Bank client, status/timeline query
 * with customer ownership, timeout sweeper backdating, and Micrometer metrics.
 */
@AutoConfigureObservability
class IntegrationLifecycleIntegrationTest extends IntegrationTestSupport {

    private static final String SECRET = "active-secret-for-test";
    private static final String KEY_ID = "xbank-2026-01";
    private static final String PARTNER_PATH = "/api/integration/claim-surveys";
    private static WireMockServer wireMock;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        WireMockServer server = wireMock();
        registry.add("app.integration.enabled", () -> "true");
        registry.add("spring.datasource.url", () ->
                "jdbc:h2:mem:lifecycle_integration_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER,VALUE");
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
        registry.add("app.integration.sweeper.initial-delay-ms", () -> "3600000");
        registry.add("app.integration.sweeper.fixed-delay-ms", () -> "3600000");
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

    @Autowired private IntegrationRequestRepository requestRepository;
    @Autowired private IntegrationRequestService requestService;
    @Autowired private IntegrationStatusHistoryRepository historyRepository;
    @Autowired private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private IntegrationMessageRepository messageRepository;
    @Autowired private PartnerResilienceRegistry resilienceRegistry;
    @Autowired private PartnerHmacSigner signer;
    @Autowired private UserRepository userRepository;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private CallbackTimeoutSweeper sweeper;
    @Autowired private JdbcTemplate jdbcTemplate;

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
    void adminRetryListsDlqCallsPartnerAgainAndStatusQueryReturnsTimeline() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(503)));
        String admin = adminToken();
        long adminId = userId("admin@insurance.com");
        UUID originalId = UUID.randomUUID();
        ObjectNode envelope = envelope(UUID.randomUUID(), originalId,
                idempotencyKey(), adminId, "ADMIN");

        MvcResult failed = submit(admin, envelope);

        assertThat(failed.getResponse().getStatus()).isEqualTo(503);
        IntegrationRequest failedRequest = requestRepository
                .findByCorrelationId(originalId).orElseThrow();
        assertThat(failedRequest.getStatus()).isEqualTo(IntegrationStatus.FAILED);
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));

        MvcResult dlq = mockMvc.perform(get("/api/admin/integration/dlq")
                        .header("Authorization", "Bearer " + admin))
                .andReturn();
        assertThat(dlq.getResponse().getStatus()).isEqualTo(200);
        JsonNode dlqBody = objectMapper.readTree(dlq.getResponse().getContentAsByteArray());
        assertThat(dlqBody.path("success").asBoolean()).isTrue();
        JsonNode entries = dlqBody.path("data");
        assertThat(entries.size()).isEqualTo(1);
        assertThat(entries.get(0).path("correlationId").asText()).isEqualTo(originalId.toString());
        assertThat(entries.get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(entries.get(0).path("failureCode").asText()).isEqualTo("PARTNER_UNAVAILABLE");

        wireMock.resetAll();
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-RETRIED\"}")));

        MvcResult retried = mockMvc.perform(post("/api/admin/integration/retry/" + originalId)
                        .header("Authorization", "Bearer " + admin))
                .andReturn();

        assertThat(retried.getResponse().getStatus()).isEqualTo(200);
        JsonNode retryBody = objectMapper.readTree(retried.getResponse().getContentAsByteArray());
        JsonNode retryData = retryBody.path("data");
        String newId = retryData.path("newCorrelationId").asText();
        assertThat(newId).isNotBlank().isNotEqualTo(originalId.toString());
        assertThat(retryData.path("originalCorrelationId").asText())
                .isEqualTo(originalId.toString());
        assertThat(retryData.path("status").asText()).isEqualTo("AWAITING_CALLBACK");
        assertThat(retryData.path("partnerReference").asText()).isEqualTo("XB-SURV-RETRIED");

        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        var partnerRequest = wireMock.getAllServeEvents().get(0).getRequest();
        JsonNode sent = objectMapper.readTree(partnerRequest.getBody());
        assertThat(sent.path("header").path("correlationId").asText()).isEqualTo(newId);
        assertThat(sent.path("header").path("idempotencyKey").asText()).startsWith("retry-");
        assertThat(sent.path("header").path("source").asText()).isEqualTo("INSURANCE_MS");
        assertThat(sent.path("request").path("metadata").path("actor").path("id").asText())
                .isEqualTo(String.valueOf(adminId));
        assertThat(sent.path("request").path("payload").path("claimNumber").asText())
                .isEqualTo("CLM-2026-000123");

        IntegrationRequest newRequest = requestRepository
                .findByCorrelationId(UUID.fromString(newId)).orElseThrow();
        assertThat(newRequest.getStatus()).isEqualTo(IntegrationStatus.AWAITING_CALLBACK);
        assertThat(newRequest.getPartnerReference()).isEqualTo("XB-SURV-RETRIED");
        assertThat(newRequest.getActorId()).isEqualTo(adminId);
        assertThat(requestRepository.findByCorrelationId(originalId).orElseThrow().getStatus())
                .isEqualTo(IntegrationStatus.FAILED);
        assertThat(historyRepository
                .findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(UUID.fromString(newId)))
                .extracting(IntegrationStatusHistory::getNewStatus)
                .containsExactly(IntegrationStatus.RECEIVED, IntegrationStatus.VALIDATED,
                        IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK);

        MvcResult status = mockMvc.perform(get("/api/integration/requests/" + newId)
                        .header("Authorization", "Bearer " + admin))
                .andReturn();
        assertThat(status.getResponse().getStatus()).isEqualTo(200);
        JsonNode statusBody = objectMapper.readTree(status.getResponse().getContentAsByteArray());
        assertThat(statusBody.path("success").asBoolean()).isTrue();
        JsonNode view = statusBody.path("data");
        assertThat(view.path("correlationId").asText()).isEqualTo(newId);
        assertThat(view.path("partnerCode").asText()).isEqualTo("XBANK");
        assertThat(view.path("status").asText()).isEqualTo("AWAITING_CALLBACK");
        assertThat(view.path("partnerReference").asText()).isEqualTo("XB-SURV-RETRIED");
        assertThat(view.path("timeline").size()).isEqualTo(4);

        Counter submitError = meterRegistry.find(IntegrationMetrics.SUBMIT_REQUESTS)
                .tags("partner", "XBANK", "outcome", "error").counter();
        Counter submitSuccess = meterRegistry.find(IntegrationMetrics.SUBMIT_REQUESTS)
                .tags("partner", "XBANK", "outcome", "success").counter();
        Counter recoverySuccess = meterRegistry.find(IntegrationMetrics.RECOVERY_REQUESTS)
                .tags("partner", "XBANK", "outcome", "success").counter();
        Counter integrationErrors = meterRegistry.find(IntegrationMetrics.ERRORS)
                .tags("operation", "submit", "partner", "XBANK",
                        "error_code", "PARTNER_UNAVAILABLE").counter();
        assertThat(submitError).isNotNull();
        assertThat(submitError.count()).isGreaterThanOrEqualTo(1.0);
        assertThat(submitSuccess).isNotNull();
        assertThat(submitSuccess.count()).isGreaterThanOrEqualTo(1.0);
        assertThat(recoverySuccess).isNotNull();
        assertThat(recoverySuccess.count()).isGreaterThanOrEqualTo(1.0);
        assertThat(integrationErrors).isNotNull();
        assertThat(integrationErrors.count()).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void customerCanReadOwnRequestButNotAnotherCustomersRequest() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-CUST\"}")));
        String customer1 = login("customer1@example.com", "Cust@123");
        String customer2 = login("customer2@example.com", "Cust@123");
        String agent = agentToken();
        long customer1Id = userId("customer1@example.com");
        UUID correlationId = UUID.randomUUID();
        ObjectNode envelope = envelope(UUID.randomUUID(), correlationId,
                idempotencyKey(), customer1Id, "CUSTOMER");

        MvcResult submitted = submit(customer1, envelope);
        assertThat(submitted.getResponse().getStatus()).isEqualTo(202);

        MvcResult ownerRead = mockMvc.perform(get("/api/integration/requests/" + correlationId)
                        .header("Authorization", "Bearer " + customer1))
                .andReturn();
        assertThat(ownerRead.getResponse().getStatus()).isEqualTo(200);
        JsonNode ownerBody = objectMapper.readTree(ownerRead.getResponse().getContentAsByteArray());
        assertThat(ownerBody.path("data").path("correlationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(ownerBody.path("data").path("timeline").size()).isGreaterThanOrEqualTo(4);

        MvcResult otherRead = mockMvc.perform(get("/api/integration/requests/" + correlationId)
                        .header("Authorization", "Bearer " + customer2))
                .andReturn();
        assertThat(otherRead.getResponse().getStatus()).isEqualTo(403);
        JsonNode otherBody = objectMapper.readTree(otherRead.getResponse().getContentAsByteArray());
        assertThat(otherBody.path("error").path("code").asText())
                .isEqualTo("IDENTITY_MISMATCH");

        MvcResult agentRead = mockMvc.perform(get("/api/integration/requests/" + correlationId)
                        .header("Authorization", "Bearer " + agent))
                .andReturn();
        assertThat(agentRead.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void adminReplayOfDeadLetteredRequestActuallyResubmitsToPartner() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-REPLAYED\"}")));
        String admin = adminToken();
        long adminId = userId("admin@insurance.com");
        UUID correlationId = UUID.randomUUID();
        ObjectNode payload = (ObjectNode) IntegrationFixtures.validRequest(objectMapper)
                .path("request").path("payload");
        requestService.createRequest(correlationId, UUID.randomUUID(), "XBANK",
                "CLAIM.SURVEY.REQUEST", "1.0", "dead-letter:" + UUID.randomUUID(),
                payload.deepCopy(), "fixture", adminId, "ADMIN", "ADMIN_PORTAL");
        requestService.transition(correlationId, IntegrationStatus.RECEIVED,
                IntegrationStatus.VALIDATED, "validated");
        requestService.transition(correlationId, IntegrationStatus.VALIDATED,
                IntegrationStatus.SUBMITTED, "submitted");
        requestService.transitionWithPartnerReference(correlationId,
                IntegrationStatus.SUBMITTED, IntegrationStatus.AWAITING_CALLBACK,
                "XB-SURV-OLD", "accepted");
        requestService.transition(correlationId, IntegrationStatus.AWAITING_CALLBACK,
                IntegrationStatus.DEAD_LETTERED, "bad callback");

        MvcResult dlq = mockMvc.perform(get("/api/admin/integration/dlq")
                        .header("Authorization", "Bearer " + admin))
                .andReturn();
        JsonNode entries = objectMapper.readTree(dlq.getResponse().getContentAsByteArray())
                .path("data");
        assertThat(entries.size()).isEqualTo(1);
        assertThat(entries.get(0).path("correlationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(entries.get(0).path("status").asText()).isEqualTo("DEAD_LETTERED");

        MvcResult replay = mockMvc.perform(
                        post("/api/admin/integration/dlq/replay/" + correlationId)
                                .header("Authorization", "Bearer " + admin))
                .andReturn();

        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        JsonNode replayData = objectMapper.readTree(replay.getResponse().getContentAsByteArray())
                .path("data");
        assertThat(replayData.path("originalCorrelationId").asText())
                .isEqualTo(correlationId.toString());
        assertThat(replayData.path("status").asText()).isEqualTo("AWAITING_CALLBACK");
        assertThat(replayData.path("partnerReference").asText())
                .isEqualTo("XB-SURV-REPLAYED");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(requestRepository.findByCorrelationId(correlationId).orElseThrow().getStatus())
                .isEqualTo(IntegrationStatus.DEAD_LETTERED);
        assertThat(requestRepository.count()).isEqualTo(2);
    }

    @Test
    void sweeperMarksBackdatedAwaitingRequestTimedOutAndRecordsMetric() throws Exception {
        wireMock.stubFor(WireMock.post(urlEqualTo("/api/claim-surveys"))
                .willReturn(jsonResponse(202, "{\"partnerReference\":\"XB-SURV-SWEEP\"}")));
        String admin = adminToken();
        UUID correlationId = UUID.randomUUID();
        ObjectNode envelope = envelope(UUID.randomUUID(), correlationId,
                idempotencyKey(), userId("admin@insurance.com"), "ADMIN");

        MvcResult submitted = submit(admin, envelope);
        assertThat(submitted.getResponse().getStatus()).isEqualTo(202);
        assertThat(requestRepository.findByCorrelationId(correlationId).orElseThrow().getStatus())
                .isEqualTo(IntegrationStatus.AWAITING_CALLBACK);

        jdbcTemplate.update(
                "update integration_request set updated_at = ? where correlation_id = ?",
                Timestamp.from(Instant.now().minusSeconds(3600)), correlationId);

        sweeper.sweepTimeouts();

        IntegrationRequest swept = requestRepository.findByCorrelationId(correlationId).orElseThrow();
        assertThat(swept.getStatus()).isEqualTo(IntegrationStatus.TIMED_OUT);
        assertThat(swept.getCompletedAt()).isNotNull();
        assertThat(historyRepository
                .findByRequest_CorrelationIdOrderByChangedAtAscIdAsc(correlationId))
                .extracting(IntegrationStatusHistory::getNewStatus)
                .contains(IntegrationStatus.TIMED_OUT);
        Counter timeouts = meterRegistry.find(IntegrationMetrics.TIMEOUTS)
                .tag("partner", "XBANK").counter();
        assertThat(timeouts).isNotNull();
        assertThat(timeouts.count()).isGreaterThanOrEqualTo(1.0);
    }

    private ObjectNode envelope(UUID messageId, UUID correlationId, String idempotencyKey,
                                long actorId, String role) throws Exception {
        ObjectNode node = IntegrationFixtures.validRequest(objectMapper);
        ObjectNode header = (ObjectNode) node.path("header");
        header.put("messageId", messageId.toString());
        header.put("correlationId", correlationId.toString());
        header.put("idempotencyKey", idempotencyKey);
        ObjectNode metadata = (ObjectNode) node.path("request").path("metadata");
        metadata.put("source", "CUSTOMER".equals(role) ? "CUSTOMER_PORTAL" : "ADMIN_PORTAL");
        ObjectNode actor = (ObjectNode) metadata.path("actor");
        actor.put("type", "USER");
        actor.put("id", Long.toString(actorId));
        actor.put("role", role);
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

    private long userId(String email) {
        return userRepository.findByEmail(email).orElseThrow().getId();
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
