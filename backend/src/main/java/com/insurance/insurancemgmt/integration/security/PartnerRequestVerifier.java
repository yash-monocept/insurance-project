package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.config.PartnerKey;
import com.insurance.insurancemgmt.integration.config.PartnerRegistry;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorCode;
import com.insurance.insurancemgmt.integration.envelope.IntegrationErrorDetail;
import com.insurance.insurancemgmt.integration.envelope.IntegrationException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Verifies the partner trust layer (ADR-0003): key id/partner, HMAC
 * signature, timestamp window and replay protection, in that order.
 *
 * <p>Failure mapping is stable and deliberately does not reveal secrets or
 * whether a key exists beyond the contract error code:</p>
 * <ul>
 *   <li>missing, unknown, disabled or unusable key id →
 *       {@code UNKNOWN_PARTNER} (401);</li>
 *   <li>missing timestamp/signature header or bad signature →
 *       {@code SIGNATURE_INVALID} (401);</li>
 *   <li>malformed or out-of-window timestamp → {@code TIMESTAMP_SKEW}
 *       (401);</li>
 *   <li>previously accepted signature within its window →
 *       {@code REPLAY_DETECTED} (401).</li>
 * </ul>
 */
public class PartnerRequestVerifier {

    public static final String HEADER_KEY_ID = "X-Partner-Key-Id";
    public static final String HEADER_TIMESTAMP = "X-Partner-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Partner-Signature";
    public static final Duration DEFAULT_TIMESTAMP_WINDOW = Duration.ofSeconds(300);

    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?Z$");
    private static final int MAX_ECHOED_KEY_ID = 80;

    private final PartnerRegistry registry;
    private final PartnerHmacSigner signer;
    private final ReplayGuard replayGuard;
    private final Clock clock;
    private final Duration timestampWindow;

    public PartnerRequestVerifier(PartnerRegistry registry, PartnerHmacSigner signer,
                                  ReplayGuard replayGuard, Clock clock,
                                  Duration timestampWindow) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.signer = Objects.requireNonNull(signer, "signer");
        this.replayGuard = Objects.requireNonNull(replayGuard, "replayGuard");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timestampWindow = Objects.requireNonNull(timestampWindow, "timestampWindow");
        if (timestampWindow.isZero() || timestampWindow.isNegative()) {
            throw new IllegalArgumentException("timestampWindow must be positive");
        }
    }

    public VerifiedPartnerRequest verify(String keyIdHeader, String timestampHeader,
                                         String signatureHeader, byte[] rawBody) {
        // 1. Resolve key id -> enabled partner + configured secret.
        String requestedKeyId = trimToNull(keyIdHeader);
        if (requestedKeyId == null) {
            throw unknownPartner(null);
        }
        Optional<PartnerKey> resolved = registry.resolveKey(requestedKeyId);
        if (resolved.isEmpty()) {
            throw unknownPartner(requestedKeyId);
        }
        PartnerKey key = resolved.get();

        // 2. Verify signature before interpreting timestamp values.
        if (timestampHeader == null || timestampHeader.isBlank()) {
            throw signatureInvalid("X-Partner-Timestamp is required");
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw signatureInvalid("X-Partner-Signature is required");
        }
        if (!signer.verify(key.secret(), timestampHeader, rawBody, signatureHeader)) {
            throw signatureInvalid("Partner request signature is invalid");
        }

        // 3. Strict UTC timestamp and ±window check.
        Instant timestamp = parseTimestamp(timestampHeader);
        Instant now = clock.instant();
        Duration skew = Duration.between(timestamp, now).abs();
        if (skew.compareTo(timestampWindow) > 0) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Partner request timestamp is outside the allowed window",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "timestamp must be within ±" + timestampWindow.toSeconds() + "s of server time")));
        }

        // 4. Replay protection for signatures already accepted in-window.
        if (!replayGuard.registerIfFresh(key.keyId(), timestamp, signatureHeader)) {
            throw new IntegrationException(
                    IntegrationErrorCode.REPLAY_DETECTED,
                    "Partner request has already been accepted (replay detected)",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_SIGNATURE,
                            "request signature was already accepted within the replay window")));
        }

        return new VerifiedPartnerRequest(
                new PartnerPrincipal(key.partnerCode(), key.keyId(), timestamp),
                signatureHeader);
    }

    private Instant parseTimestamp(String timestampHeader) {
        if (!TIMESTAMP_PATTERN.matcher(timestampHeader).matches()) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Partner request timestamp is malformed",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "must be ISO-8601 UTC with a trailing Z")));
        }
        try {
            return Instant.parse(timestampHeader);
        } catch (DateTimeParseException ex) {
            throw new IntegrationException(
                    IntegrationErrorCode.TIMESTAMP_SKEW,
                    "Partner request timestamp is malformed",
                    null,
                    List.of(new IntegrationErrorDetail(HEADER_TIMESTAMP,
                            "must be ISO-8601 UTC with a trailing Z")));
        }
    }

    private IntegrationException unknownPartner(String keyId) {
        String display = keyId == null ? null : abbreviate(keyId);
        String message = display == null
                ? "Partner key id is required"
                : "Unknown or disabled partner key: " + display;
        return new IntegrationException(
                IntegrationErrorCode.UNKNOWN_PARTNER,
                message,
                null,
                List.of(new IntegrationErrorDetail(HEADER_KEY_ID,
                        "key id is not registered for an enabled partner")));
    }

    private IntegrationException signatureInvalid(String message) {
        return new IntegrationException(
                IntegrationErrorCode.SIGNATURE_INVALID,
                message,
                null,
                List.of(new IntegrationErrorDetail(HEADER_SIGNATURE,
                        "missing or invalid partner signature")));
    }

    private String abbreviate(String value) {
        return value.length() <= MAX_ECHOED_KEY_ID ? value : value.substring(0, MAX_ECHOED_KEY_ID);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Successful trust verification result: the authenticated principal plus
     * the canonical signature header used for replay tracking.
     */
    public record VerifiedPartnerRequest(PartnerPrincipal principal, String signature) {
        public VerifiedPartnerRequest {
            Objects.requireNonNull(principal, "principal");
            Objects.requireNonNull(signature, "signature");
        }
    }
}
