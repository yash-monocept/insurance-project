package com.insurance.insurancemgmt.integration.client.xbank;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.insurance.insurancemgmt.integration.client.PartnerClient;
import com.insurance.insurancemgmt.integration.client.PartnerClientException;
import com.insurance.insurancemgmt.integration.client.PartnerSubmitResult;
import com.insurance.insurancemgmt.integration.client.Sleeper;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilience;
import com.insurance.insurancemgmt.integration.client.resilience.PartnerResilienceRegistry;
import com.insurance.insurancemgmt.integration.client.xbank.dto.XBankSubmitResponse;
import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import com.insurance.insurancemgmt.integration.config.Partner;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.security.PartnerHmacSigner;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * X Bank outbound client (M5).
 *
 * <p>Each HTTP attempt is signed with the partner's active HMAC key over the
 * exact request bytes using fresh {@code X-Partner-Timestamp} and signature
 * values. The request body (and therefore the {@code idempotencyKey}) stays
 * identical across retries so the partner can dedupe. Connection failures,
 * timeouts and 5xx responses are retried with exponential backoff + jitter up
 * to the configured maximum; 4xx responses are never retried. A per-partner
 * circuit breaker and bulkhead bound failure impact (ADR-0004).</p>
 */
public class XBankPartnerClient implements PartnerClient {

    public static final String SUBMIT_PATH = "/api/claim-surveys";
    public static final String HEADER_KEY_ID = "X-Partner-Key-Id";
    public static final String HEADER_TIMESTAMP = "X-Partner-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Partner-Signature";
    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";

    private final ObjectMapper objectMapper;
    private final PartnerHmacSigner signer;
    private final PartnerResilienceRegistry resilienceRegistry;
    private final IntegrationProperties.Resilience resilienceConfig;
    private final Clock clock;
    private final Sleeper sleeper;
    private final XBankMapper mapper;

    public XBankPartnerClient(ObjectMapper objectMapper,
                              PartnerHmacSigner signer,
                              PartnerResilienceRegistry resilienceRegistry,
                              IntegrationProperties.Resilience resilienceConfig,
                              Clock clock) {
        this(objectMapper, signer, resilienceRegistry, resilienceConfig, clock, Thread::sleep,
                new XBankMapper());
    }

    public XBankPartnerClient(ObjectMapper objectMapper,
                              PartnerHmacSigner signer,
                              PartnerResilienceRegistry resilienceRegistry,
                              IntegrationProperties.Resilience resilienceConfig,
                              Clock clock,
                              Sleeper sleeper,
                              XBankMapper mapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.signer = Objects.requireNonNull(signer, "signer");
        this.resilienceRegistry = Objects.requireNonNull(resilienceRegistry, "resilienceRegistry");
        this.resilienceConfig = Objects.requireNonNull(resilienceConfig, "resilienceConfig");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public PartnerSubmitResult submit(Partner partner, String keyId, String signingSecret,
                                      byte[] rawBody, UUID correlationId) {
        Objects.requireNonNull(partner, "partner");
        Objects.requireNonNull(rawBody, "rawBody");
        Objects.requireNonNull(correlationId, "correlationId");
        if (keyId == null || keyId.isBlank() || signingSecret == null || signingSecret.isBlank()) {
            throw new PartnerClientException(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner signing key is not configured");
        }
        PartnerResilience resilience = resilienceRegistry.forPartner(partner.getCode());
        if (!resilience.tryAcquireBulkhead()) {
            throw new PartnerClientException(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner concurrency limit reached");
        }
        try {
            int attempt = 0;
            while (true) {
                attempt++;
                if (!resilience.tryAcquireCircuit()) {
                    throw new PartnerClientException(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                            "Partner circuit is open");
                }
                try {
                    PartnerSubmitResult result = executeOnce(
                            partner, keyId, signingSecret, rawBody, correlationId);
                    resilience.recordSuccess();
                    return result;
                } catch (TransientFailure ex) {
                    resilience.recordFailure();
                    if (attempt > resilienceConfig.maxRetries()) {
                        throw new PartnerClientException(ex.code, ex.getMessage());
                    }
                    sleepBackoff(attempt);
                } catch (NonRetryableFailure ex) {
                    // The partner responded with a definitive result (4xx or
                    // malformed response); it is reachable, so the breaker resets.
                    resilience.recordSuccess();
                    throw new PartnerClientException(ex.code, ex.getMessage());
                }
            }
        } finally {
            resilience.releaseBulkhead();
        }
    }

    private PartnerSubmitResult executeOnce(Partner partner, String keyId, String signingSecret,
                                            byte[] rawBody, UUID correlationId) {
        String timestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String signature = signer.sign(signingSecret, timestamp, rawBody);

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(partner.getConnectTimeoutMs());
        requestFactory.setReadTimeout(partner.getReadTimeoutMs());
        RestClient client = RestClient.builder().requestFactory(requestFactory).build();
        String url = baseUrl(partner) + SUBMIT_PATH;

        try {
            ResponseEntity<String> response = client.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header(HEADER_CORRELATION_ID, correlationId.toString())
                    .header(HEADER_KEY_ID, keyId)
                    .header(HEADER_TIMESTAMP, timestamp)
                    .header(HEADER_SIGNATURE, signature)
                    .body(rawBody)
                    .retrieve()
                    .toEntity(String.class);
            int status = response.getStatusCode().value();
            if (status != 200 && status != 202) {
                throw new NonRetryableFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                        "Partner returned unexpected HTTP " + status);
            }
            if (response.getBody() == null || response.getBody().isBlank()) {
                throw new NonRetryableFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                        "Partner submit response was empty");
            }
            XBankSubmitResponse dto = objectMapper.readValue(
                    response.getBody(), XBankSubmitResponse.class);
            return mapper.toSubmitResult(dto);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status >= 500) {
                throw new TransientFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                        "Partner returned HTTP " + status);
            }
            throw new NonRetryableFailure(mapClientError(status),
                    "Partner rejected submit with HTTP " + status);
        } catch (ResourceAccessException ex) {
            throw new TransientFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner call timed out or could not connect");
        } catch (JsonProcessingException ex) {
            throw new NonRetryableFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner submit response was not valid JSON");
        } catch (IllegalArgumentException ex) {
            throw new NonRetryableFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner submit response was invalid");
        } catch (RestClientException ex) {
            throw new TransientFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner call failed");
        }
    }

    private IntegrationErrorCode mapClientError(int status) {
        if (status == 409) {
            return IntegrationErrorCode.DUPLICATE_REQUEST;
        }
        if (status == 401 || status == 403) {
            return IntegrationErrorCode.SIGNATURE_INVALID;
        }
        return IntegrationErrorCode.PAYLOAD_INVALID;
    }

    private void sleepBackoff(int attempt) {
        double factor = Math.pow(resilienceConfig.backoffMultiplier(), attempt - 1);
        long delay = Math.min(resilienceConfig.maxBackoffMs(),
                Math.round(resilienceConfig.initialBackoffMs() * factor));
        if (resilienceConfig.retryJitterMs() > 0) {
            delay += ThreadLocalRandom.current().nextLong(resilienceConfig.retryJitterMs() + 1);
        }
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PartnerClientException(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner retry was interrupted");
        }
    }

    private String baseUrl(Partner partner) {
        String baseUrl = partner.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new NonRetryableFailure(IntegrationErrorCode.PARTNER_UNAVAILABLE,
                    "Partner base URL is not configured");
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static final class TransientFailure extends RuntimeException {
        private final IntegrationErrorCode code;

        private TransientFailure(IntegrationErrorCode code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final class NonRetryableFailure extends RuntimeException {
        private final IntegrationErrorCode code;

        private NonRetryableFailure(IntegrationErrorCode code, String message) {
            super(message);
            this.code = code;
        }
    }
}
