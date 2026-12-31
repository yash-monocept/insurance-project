package com.insurance.insurancemgmt.integration.client.xbank;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.insurance.insurancemgmt.integration.client.PartnerClientException;
import com.insurance.insurancemgmt.integration.client.PartnerSubmitResult;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilience;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.config.PartnerAuthType;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import com.insurance.insurancemgmt.integration.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XBankPartnerClientTest {

    private static final String SECRET = "active-secret-for-test";
    private static final String KEY_ID = "xbank-2026-01";
    private static final UUID CORRELATION_ID =
            UUID.fromString("6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d");

    private WireMockServer wireMock;
    private MutableClock clock;
    private PartnerHmacSigner signer;
    private PartnerResilienceRegistry resilienceRegistry;
    private List<Long> sleeps;
    private XBankPartnerClient client;
    private byte[] rawBody;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        clock = new MutableClock(Instant.parse("2026-12-30T10:15:30Z"));
        signer = new PartnerHmacSigner();
        sleeps = new ArrayList<>();
        resilienceRegistry = new PartnerResilienceRegistry(defaultResilience(), clock);
        client = new XBankPartnerClient(new ObjectMapper(), signer, resilienceRegistry,
                defaultResilience(), clock, sleeps::add, new XBankMapper());
        rawBody = "{\"header\":{\"messageId\":\"1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8\"}}"
                .getBytes(StandardCharsets.UTF_8);
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    @Test
    void signsEachAttemptAndSendsRequiredHeadersAndExactBody() {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"partnerReference\":\"XB-SURV-7781\"}")));

        PartnerSubmitResult result = client.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID);

        assertThat(result.partnerReference()).isEqualTo("XB-SURV-7781");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        var request = wireMock.getAllServeEvents().get(0).getRequest();
        assertThat(request.getMethod().getName()).isEqualTo("POST");
        assertThat(request.getBodyAsString()).isEqualTo(new String(rawBody, StandardCharsets.UTF_8));
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        assertThat(request.getHeader("X-Partner-Key-Id")).isEqualTo(KEY_ID);
        assertThat(request.getHeader("X-Partner-Timestamp")).isEqualTo(timestamp);
        assertThat(request.getHeader("X-Partner-Signature"))
                .isEqualTo(signer.sign(SECRET, timestamp, rawBody));
        assertThat(request.getHeader("X-Correlation-Id")).isEqualTo(CORRELATION_ID.toString());
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
        assertThat(sleeps).isEmpty();
    }

    @Test
    void acceptsHttp200WithPartnerReference() {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"partnerReference\":\"XB-SURV-9000\"}")));

        PartnerSubmitResult result = client.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID);
        assertThat(result.partnerReference()).isEqualTo("XB-SURV-9000");
    }

    @Test
    void retriesServerErrorsWithSameBodyUpToThreeAttemptsThenSucceeds() {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys")).inScenario("retry")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("second"));
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys")).inScenario("retry")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("third"));
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys")).inScenario("retry")
                .whenScenarioStateIs("third")
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"partnerReference\":\"XB-SURV-7781\"}")));

        PartnerSubmitResult result = client.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID);

        assertThat(result.partnerReference()).isEqualTo("XB-SURV-7781");
        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(sleeps).hasSize(2);
        assertThat(sleeps.get(0)).isEqualTo(10L);
        assertThat(sleeps.get(1)).isEqualTo(20L);
        var requests = wireMock.getAllServeEvents();
        assertThat(requests).hasSize(3);
        assertThat(requests).allSatisfy(event ->
                assertThat(event.getRequest().getBodyAsString())
                        .isEqualTo(new String(rawBody, StandardCharsets.UTF_8)));
    }

    @Test
    void exhaustsRetriesOnPersistentServerError() {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> client.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID))
                .isInstanceOfSatisfying(PartnerClientException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.PARTNER_UNAVAILABLE));

        wireMock.verify(3, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(sleeps).hasSize(2);
    }

    @Test
    void doesNotRetryClientErrorsAndMapsThemToContractCodes() {
        int[][] cases = {
                {400, 400}, {404, 400}, {422, 400},
                {401, 401}, {403, 401},
                {409, 409}
        };
        String[] expected = {
                "PAYLOAD_INVALID", "PAYLOAD_INVALID", "PAYLOAD_INVALID",
                "SIGNATURE_INVALID", "SIGNATURE_INVALID",
                "DUPLICATE_REQUEST"
        };
        for (int i = 0; i < cases.length; i++) {
            int partnerStatus = cases[i][0];
            int expectedHttpStatus = cases[i][1];
            wireMock.resetAll();
            wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                    .willReturn(aResponse().withStatus(partnerStatus)));
            IntegrationErrorCode expectedCode = IntegrationErrorCode.valueOf(expected[i]);
            assertThatThrownBy(() -> client.submit(partner(2000, 5000), KEY_ID, SECRET,
                    rawBody, CORRELATION_ID))
                    .isInstanceOfSatisfying(PartnerClientException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(expectedCode);
                        assertThat(ex.getCode().httpStatus()).isEqualTo(expectedHttpStatus);
                    });
            wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
            assertThat(sleeps).isEmpty();
        }
    }

    @Test
    void retriesTimeoutsAndFailsAfterConfiguredAttempts() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"partnerReference\":\"XB-SURV-LATE\"}")
                        .withFixedDelay(150)));
        IntegrationProperties.Resilience singleRetry =
                new IntegrationProperties.Resilience(1, 10, 2.0, 100, 5, 30, 1, 5, 30, 0);
        XBankPartnerClient timeoutClient = new XBankPartnerClient(new ObjectMapper(), signer,
                new PartnerResilienceRegistry(singleRetry, clock), singleRetry, clock,
                sleeps::add, new XBankMapper());

        assertThatThrownBy(() -> timeoutClient.submit(partner(1000, 50), KEY_ID, SECRET,
                rawBody, CORRELATION_ID))
                .isInstanceOfSatisfying(PartnerClientException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.PARTNER_UNAVAILABLE));
        // Wait for WireMock to finish recording the delayed responses that the
        // client already timed out on.
        Thread.sleep(350);
        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(sleeps).containsExactly(10L);
    }

    @Test
    void rejectsInvalidPartnerResponseWithoutRetrying() {
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{}")));

        assertThatThrownBy(() -> client.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID))
                .isInstanceOfSatisfying(PartnerClientException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.PARTNER_UNAVAILABLE));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        assertThat(sleeps).isEmpty();
    }

    @Test
    void opensCircuitAfterThresholdAndRejectsCallsUntilOpenDurationPasses() {
        IntegrationProperties.Resilience circuitConfig =
                new IntegrationProperties.Resilience(2, 10, 2.0, 100, 2, 30, 1, 5, 30, 0);
        PartnerResilienceRegistry registry = new PartnerResilienceRegistry(circuitConfig, clock);
        List<Long> circuitSleeps = new ArrayList<>();
        XBankPartnerClient circuitClient = new XBankPartnerClient(new ObjectMapper(), signer,
                registry, circuitConfig, clock, circuitSleeps::add, new XBankMapper());
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> circuitClient.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID))
                .isInstanceOf(PartnerClientException.class);
        // Threshold of 2 is reached during the retry loop; the remaining retry
        // is rejected by the open circuit without another HTTP call.
        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/claim-surveys")));
        PartnerResilience resilience = registry.forPartner("XBANK");
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.OPEN);

        assertThatThrownBy(() -> circuitClient.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID))
                .isInstanceOfSatisfying(PartnerClientException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.PARTNER_UNAVAILABLE);
                    assertThat(ex.getMessage()).contains("circuit");
                });
        wireMock.verify(2, postRequestedFor(urlEqualTo("/api/claim-surveys")));

        clock.advance(Duration.ofSeconds(31));
        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo("/api/claim-surveys"))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"partnerReference\":\"XB-SURV-7781\"}")));

        PartnerSubmitResult result = circuitClient.submit(partner(2000, 5000), KEY_ID, SECRET,
                rawBody, CORRELATION_ID);
        assertThat(result.partnerReference()).isEqualTo("XB-SURV-7781");
        assertThat(resilience.state()).isEqualTo(PartnerResilience.CircuitState.CLOSED);
    }

    @Test
    void rejectsMissingSigningCredentialsWithoutCallingPartner() {
        assertThatThrownBy(() -> client.submit(partner(2000, 5000), KEY_ID, "  ",
                rawBody, CORRELATION_ID))
                .isInstanceOfSatisfying(PartnerClientException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(IntegrationErrorCode.PARTNER_UNAVAILABLE));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/api/claim-surveys")));
    }

    private IntegrationProperties.Resilience defaultResilience() {
        return new IntegrationProperties.Resilience(2, 10, 2.0, 100, 5, 30, 1, 5, 30, 0);
    }

    private Partner partner(int connectTimeoutMs, int readTimeoutMs) {
        return new Partner(null, "XBANK", "X Bank", true, wireMock.baseUrl(),
                connectTimeoutMs, readTimeoutMs, 1800, "1.0",
                PartnerAuthType.HMAC_SHA256, KEY_ID, null, null, null);
    }
}
