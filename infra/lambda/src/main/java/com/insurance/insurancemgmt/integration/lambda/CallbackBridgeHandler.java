package com.insurance.insurancemgmt.integration.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Lambda callback bridge (M8).
 *
 * <p>Consumes messages from the {@code partner-callbacks} SQS queue via an event
 * source mapping, verifies the partner HMAC-SHA256 signature carried in the SQS
 * message attributes, calls the MS internal callback endpoint
 * ({@code POST /internal/integration/callbacks}) with a freshly signed partner
 * request plus the Lambda service credential, and reports partial batch failure
 * so SQS retries only the messages that failed.</p>
 *
 * <p>Environment variables (read by the no-arg Lambda constructor):</p>
 * <ul>
 *   <li>{@code MS_CALLBACK_URL} - full URL of the MS callback endpoint (required)</li>
 *   <li>{@code LAMBDA_SERVICE_KEY_ID} - signing key id for Lambda-to-MS calls</li>
 *   <li>{@code LAMBDA_SERVICE_SECRET} - signing secret for Lambda-to-MS calls</li>
 *   <li>{@code PARTNER_ACTIVE_KEY_ID} - partner's active key id for signature verification</li>
 *   <li>{@code PARTNER_ACTIVE_KEY_SECRET} - partner's active key secret</li>
 *   <li>{@code CALLBACK_TIMEOUT_SECONDS} - HTTP timeout for MS callback calls (default 30)</li>
 * </ul>
 *
 * <p>The handler is immutable after construction and safe to reuse across
 * warm invocations.</p>
 */
public class CallbackBridgeHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {

    private static final String HEADER_PARTNER_KEY_ID = "X-Partner-Key-Id";
    private static final String HEADER_PARTNER_TIMESTAMP = "X-Partner-Timestamp";
    private static final String HEADER_PARTNER_SIGNATURE = "X-Partner-Signature";
    private static final String HEADER_LAMBDA_KEY_ID = "X-Lambda-Key-Id";
    private static final String HEADER_LAMBDA_TIMESTAMP = "X-Lambda-Timestamp";
    private static final String HEADER_LAMBDA_SIGNATURE = "X-Lambda-Signature";
    private static final String HEADER_CORRELATION_ID = "X-Correlation-Id";

    private static final String ATTR_KEY_ID = "keyId";
    private static final String ATTR_TIMESTAMP = "timestamp";
    private static final String ATTR_SIGNATURE = "signature";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock clock;
    private final RestClient restClient;
    private final String msCallbackUrl;
    private final String lambdaKeyId;
    private final String lambdaSecret;
    private final String partnerKeyId;
    private final String partnerSecret;

    /** Production / AWS Lambda entry point. */
    public CallbackBridgeHandler() {
        this(Config.fromEnvironment(System.getenv(), Clock.systemUTC()));
    }

    /** Testable constructor with explicit configuration. */
    public CallbackBridgeHandler(Config config) {
        Objects.requireNonNull(config, "config");
        this.msCallbackUrl = config.requireMsCallbackUrl();
        this.lambdaKeyId = config.requireLambdaKeyId();
        this.lambdaSecret = config.requireLambdaSecret();
        this.partnerKeyId = config.requirePartnerKeyId();
        this.partnerSecret = config.requirePartnerSecret();
        this.clock = Objects.requireNonNull(config.clock(), "clock");
        int timeoutSeconds = config.callbackTimeoutSeconds() > 0 ? config.callbackTimeoutSeconds() : 30;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(timeoutSeconds));
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        List<BatchItemFailure> failures = new ArrayList<>();
        if (event == null || event.getRecords() == null) {
            return new SQSBatchResponse(failures);
        }

        for (SQSEvent.SQSMessage message : event.getRecords()) {
            try {
                processMessage(message, context);
            } catch (Exception ex) {
                log(context, "Callback processing failed for messageId=" + safeMessageId(message)
                        + ": " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                failures.add(new BatchItemFailure(message.getMessageId()));
            }
        }

        return new SQSBatchResponse(failures);
    }

    private void processMessage(SQSEvent.SQSMessage message, Context context) {
        String body = message.getBody();
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("SQS message body is empty");
        }
        String keyId = attribute(message, ATTR_KEY_ID);
        if (keyId == null) {
            keyId = partnerKeyId;
        }
        String timestamp = attribute(message, ATTR_TIMESTAMP);
        String signature = attribute(message, ATTR_SIGNATURE);
        if (timestamp == null || signature == null) {
            throw new IllegalArgumentException("Missing signature headers in SQS message attributes");
        }
        if (!partnerKeyId.equals(keyId)) {
            throw new SecurityException("Unknown key id: " + keyId);
        }

        byte[] rawBody = body.getBytes(StandardCharsets.UTF_8);

        // 1. Verify the partner signature that travelled through SQS.
        if (!PartnerHmacSigner.verify(partnerSecret, timestamp, rawBody, signature)) {
            throw new SecurityException("Invalid partner HMAC signature");
        }

        // 2. Parse the envelope to extract the correlation id.
        JsonNode envelope;
        try {
            envelope = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Callback body is not valid JSON", ex);
        }
        String correlationId = envelope.path("header").path("correlationId").asText("");
        if (correlationId.isBlank()) {
            throw new IllegalArgumentException("Callback envelope is missing header.correlationId");
        }

        // 3. Call MS with a fresh partner signature (the original signature may be
        // outside the 300s replay window by the time SQS delivers it) and with the
        // Lambda service credential.
        callMsCallback(rawBody, keyId, correlationId);

        log(context, "Processed callback for correlationId=" + correlationId
                + " messageId=" + message.getMessageId());
    }

    private void callMsCallback(byte[] rawBody, String keyId, String correlationId) {
        String freshTimestamp = PartnerHmacSigner.formatTimestamp(clock.instant());
        String partnerSignature = PartnerHmacSigner.sign(partnerSecret, freshTimestamp, rawBody);
        String lambdaSignature = PartnerHmacSigner.sign(lambdaSecret, freshTimestamp, rawBody);

        try {
            ResponseEntity<Void> response = restClient.post()
                    .uri(URI.create(msCallbackUrl))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HEADER_PARTNER_KEY_ID, keyId)
                    .header(HEADER_PARTNER_TIMESTAMP, freshTimestamp)
                    .header(HEADER_PARTNER_SIGNATURE, partnerSignature)
                    .header(HEADER_LAMBDA_KEY_ID, lambdaKeyId)
                    .header(HEADER_LAMBDA_TIMESTAMP, freshTimestamp)
                    .header(HEADER_LAMBDA_SIGNATURE, lambdaSignature)
                    .header(HEADER_CORRELATION_ID, correlationId)
                    .body(rawBody)
                    .retrieve()
                    .toBodilessEntity();
            int status = response.getStatusCode().value();
            if (status >= 400) {
                throw new IllegalStateException("MS callback returned HTTP " + status);
            }
        } catch (RestClientResponseException ex) {
            throw new IllegalStateException(
                    "MS callback error: HTTP " + ex.getStatusCode().value(), ex);
        } catch (ResourceAccessException ex) {
            throw new IllegalStateException("MS callback connection failed", ex);
        }
    }

    private static String attribute(SQSEvent.SQSMessage message, String name) {
        Map<String, SQSEvent.MessageAttribute> attributes = message.getMessageAttributes();
        if (attributes == null) {
            return null;
        }
        SQSEvent.MessageAttribute attribute = attributes.get(name);
        if (attribute == null) {
            return null;
        }
        String value = attribute.getStringValue();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String safeMessageId(SQSEvent.SQSMessage message) {
        return message == null ? null : message.getMessageId();
    }

    private static void log(Context context, String message) {
        if (context != null && context.getLogger() != null) {
            context.getLogger().log(message);
        }
    }

    /**
     * Explicit handler configuration. The no-arg constructor populates this
     * from environment variables; tests can supply values directly instead of
     * mutating process environment.
     */
    public record Config(
            String msCallbackUrl,
            String lambdaKeyId,
            String lambdaSecret,
            String partnerKeyId,
            String partnerSecret,
            int callbackTimeoutSeconds,
            Clock clock) {

        public Config {
            Objects.requireNonNull(clock, "clock");
        }

        public static Config fromEnvironment(Map<String, String> env, Clock clock) {
            Objects.requireNonNull(env, "env");
            int timeout = 30;
            String rawTimeout = env.get("CALLBACK_TIMEOUT_SECONDS");
            if (rawTimeout != null && !rawTimeout.isBlank()) {
                try {
                    timeout = Integer.parseInt(rawTimeout.trim());
                } catch (NumberFormatException ex) {
                    throw new IllegalStateException(
                            "CALLBACK_TIMEOUT_SECONDS must be an integer", ex);
                }
            }
            return new Config(
                    env.get("MS_CALLBACK_URL"),
                    env.get("LAMBDA_SERVICE_KEY_ID"),
                    env.get("LAMBDA_SERVICE_SECRET"),
                    env.get("PARTNER_ACTIVE_KEY_ID"),
                    env.get("PARTNER_ACTIVE_KEY_SECRET"),
                    timeout,
                    clock);
        }

        String requireMsCallbackUrl() {
            return require(msCallbackUrl, "MS_CALLBACK_URL");
        }

        String requireLambdaKeyId() {
            return require(lambdaKeyId, "LAMBDA_SERVICE_KEY_ID");
        }

        String requireLambdaSecret() {
            return require(lambdaSecret, "LAMBDA_SERVICE_SECRET");
        }

        String requirePartnerKeyId() {
            return require(partnerKeyId, "PARTNER_ACTIVE_KEY_ID");
        }

        String requirePartnerSecret() {
            return require(partnerSecret, "PARTNER_ACTIVE_KEY_SECRET");
        }

        private static String require(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalStateException("Required configuration value not set: " + name);
            }
            return value.trim();
        }
    }

    /**
     * Minimal HMAC signer duplicate for the Lambda module (avoids a dependency on
     * the monolith's integration package). Mirrors
     * {@code com.insurance.insurancemgmt.integration.security.PartnerHmacSigner}.
     */
    static final class PartnerHmacSigner {

        static final String SIGNATURE_PREFIX = "v1=";
        private static final String ALGORITHM = "HmacSHA256";
        private static final Pattern SIGNATURE_PATTERN = Pattern.compile("^v1=[0-9a-f]{64}$");

        private PartnerHmacSigner() {
        }

        static String formatTimestamp(Instant timestamp) {
            Objects.requireNonNull(timestamp, "timestamp");
            Instant truncated = timestamp.truncatedTo(ChronoUnit.MILLIS);
            return DateTimeFormatter.ISO_INSTANT.format(truncated);
        }

        static String sign(String secret, String timestamp, byte[] rawBody) {
            if (secret == null || secret.isBlank()) {
                throw new IllegalArgumentException("Partner secret must not be blank");
            }
            return SIGNATURE_PREFIX + hmacSha256Hex(secret, stringToSign(timestamp, rawBody));
        }

        static boolean verify(String secret, String timestamp, byte[] rawBody, String signatureHeader) {
            if (secret == null || secret.isBlank()
                    || timestamp == null || timestamp.isBlank()
                    || rawBody == null
                    || signatureHeader == null
                    || !SIGNATURE_PATTERN.matcher(signatureHeader).matches()) {
                return false;
            }
            String expected = SIGNATURE_PREFIX
                    + hmacSha256Hex(secret, stringToSign(timestamp, rawBody));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    signatureHeader.getBytes(StandardCharsets.US_ASCII));
        }

        private static String stringToSign(String timestamp, byte[] rawBody) {
            return timestamp + "\n" + sha256Hex(rawBody);
        }

        private static String sha256Hex(byte[] rawBytes) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                return HexFormat.of().formatHex(digest.digest(rawBytes));
            } catch (GeneralSecurityException ex) {
                throw new IllegalStateException("SHA-256 is not available", ex);
            }
        }

        private static String hmacSha256Hex(String secret, String data) {
            try {
                Mac mac = Mac.getInstance(ALGORITHM);
                mac.init(new SecretKeySpec(
                        secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
                return HexFormat.of().formatHex(mac.doFinal(
                        data.getBytes(StandardCharsets.UTF_8)));
            } catch (GeneralSecurityException ex) {
                throw new IllegalStateException("HMAC-SHA256 is not available", ex);
            }
        }
    }
}
