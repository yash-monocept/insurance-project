package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Verifies the Lambda callback bridge's service credential on
 * {@code /internal/integration/**} (ADR-0003). The Lambda signs the same
 * canonical string as partners ({@code timestamp + "\n" + sha256Hex(body)})
 * with its own service secret and sends {@code X-Lambda-Key-Id},
 * {@code X-Lambda-Timestamp} and {@code X-Lambda-Signature}.
 *
 * <p>Verification is fail-closed: if no service key id/secret is configured,
 * every internal callback request is rejected.</p>
 */
public class LambdaRequestVerifier {

    public static final String HEADER_KEY_ID = "X-Lambda-Key-Id";
    public static final String HEADER_TIMESTAMP = "X-Lambda-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Lambda-Signature";
    public static final String INTERNAL_PATH_PREFIX = "/internal/integration/";

    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?Z$");

    private final PartnerHmacSigner signer;
    private final ReplayGuard replayGuard;
    private final Clock clock;
    private final Duration timestampWindow;
    private final String expectedKeyId;
    private final String secret;

    public LambdaRequestVerifier(PartnerHmacSigner signer,
                                 ReplayGuard replayGuard,
                                 Clock clock,
                                 Duration timestampWindow,
                                 String expectedKeyId,
                                 String secret) {
        this.signer = Objects.requireNonNull(signer, "signer");
        this.replayGuard = Objects.requireNonNull(replayGuard, "replayGuard");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timestampWindow = Objects.requireNonNull(timestampWindow, "timestampWindow");
        this.expectedKeyId = expectedKeyId == null ? "" : expectedKeyId.trim();
        this.secret = secret == null ? "" : secret.trim();
    }

    public boolean isConfigured() {
        return !expectedKeyId.isEmpty() && !secret.isEmpty();
    }

    public void verify(String keyIdHeader, String timestampHeader,
                       String signatureHeader, byte[] rawBody) {
        if (!isConfigured()) {
            throw new IntegrationException(
                    IntegrationErrorCode.SIGNATURE_INVALID,
                    "Lambda service credential is not configured",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_KEY_ID,
                            "internal callback path requires a configured Lambda service credential")));
        }
        if (keyIdHeader == null || !constantTimeEquals(expectedKeyId, keyIdHeader.trim())) {
            throw signatureInvalid("Unknown Lambda service key id");
        }
        if (timestampHeader == null || timestampHeader.isBlank()) {
            throw signatureInvalid("X-Lambda-Timestamp is required");
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw signatureInvalid("X-Lambda-Signature is required");
        }
        if (!signer.verify(secret, timestampHeader, rawBody, signatureHeader)) {
            throw signatureInvalid("Lambda service request signature is invalid");
        }
        Instant timestamp = parseTimestamp(timestampHeader);
        Duration skew = Duration.between(timestamp, clock.instant()).abs();
        if (skew.compareTo(timestampWindow) > 0) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Lambda request timestamp is outside the allowed window",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "timestamp must be within ±" + timestampWindow.toSeconds() + "s of server time")));
        }
        if (!replayGuard.registerIfFresh("lambda:" + expectedKeyId, timestamp, signatureHeader)) {
            throw new IntegrationException(
                    IntegrationErrorCode.REPLAY_DETECTED,
                    "Lambda request has already been accepted (replay detected)",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_SIGNATURE,
                            "request signature was already accepted within the replay window")));
        }
    }

    private Instant parseTimestamp(String timestampHeader) {
        if (!TIMESTAMP_PATTERN.matcher(timestampHeader).matches()) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Lambda request timestamp is malformed",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "must be ISO-8601 UTC with a trailing Z")));
        }
        try {
            return Instant.parse(timestampHeader);
        } catch (DateTimeParseException ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Lambda request timestamp is malformed",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "must be ISO-8601 UTC with a trailing Z")));
        }
    }

    private IntegrationException signatureInvalid(String message) {
        return new IntegrationException(
                IntegrationErrorCode.SIGNATURE_INVALID,
                message,
                null,
                List.of(new IntegrationErrorDetail(HEADER_SIGNATURE,
                        "missing or invalid Lambda service signature")));
    }

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
