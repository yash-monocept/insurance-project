package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.envelope.PayloadHash;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * HMAC-SHA256 signing and verification for the partner transport contract
 * (ADR-0003).
 *
 * <pre>
 * stringToSign = timestamp + "\n" + lowercaseHex(SHA-256(rawBodyBytes))
 * signature    = "v1=" + lowercaseHex(HMAC-SHA256(secret, stringToSign))
 * </pre>
 *
 * <p>The same primitive signs outbound submits (M5) and verifies inbound
 * callbacks (M3). Verification accepts only the canonical lowercase
 * {@code v1=<64 hex>} form and compares with {@link MessageDigest#isEqual}
 * so signature comparison does not leak matching-prefix timing.</p>
 */
public class PartnerHmacSigner {

    public static final String SIGNATURE_PREFIX = "v1=";
    private static final String ALGORITHM = "HmacSHA256";
    private static final Pattern SIGNATURE_PATTERN = Pattern.compile("^v1=[0-9a-f]{64}$");

    /**
     * Formats a signing timestamp as UTC ISO-8601 with second or millisecond
     * precision (ADR-0002).
     */
    public static String formatTimestamp(Instant timestamp) {
        Objects.requireNonNull(timestamp, "timestamp");
        Instant truncated = timestamp.truncatedTo(ChronoUnit.MILLIS);
        return DateTimeFormatter.ISO_INSTANT.format(truncated);
    }

    /**
     * Builds the exact string-to-sign for a timestamp and raw body.
     */
    public static String stringToSign(String timestamp, byte[] rawBody) {
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(rawBody, "rawBody");
        return timestamp + "\n" + PayloadHash.sha256Hex(rawBody);
    }

    /**
     * Signs {@code rawBody} with the partner secret. The timestamp is used
     * verbatim in the string-to-sign; callers should send the same string in
     * {@code X-Partner-Timestamp}.
     */
    public String sign(String secret, String timestamp, byte[] rawBody) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Partner secret must not be blank");
        }
        return SIGNATURE_PREFIX + hmacSha256Hex(secret, stringToSign(timestamp, rawBody));
    }

    /**
     * Verifies a signature header against the secret, timestamp and raw body.
     * Returns {@code false} for malformed headers, missing inputs or any
     * signature mismatch without throwing.
     */
    public boolean verify(String secret, String timestamp, byte[] rawBody, String signatureHeader) {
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

    private String hmacSha256Hex(String secret, String data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            byte[] digest = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 is not available", ex);
        }
    }
}
